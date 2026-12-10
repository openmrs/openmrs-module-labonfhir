package org.openmrs.module.labonfhir.api.util;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.Concept;
import org.openmrs.Encounter;
import org.openmrs.Form;
import org.openmrs.Obs;
import org.openmrs.api.ConceptService;
import org.openmrs.api.context.Context;
import org.openmrs.util.OpenmrsClassLoader;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * Decides where a returned lab result obs belongs so that the HTML form the order came from shows
 * it. The form's own layout is the reference: a result whose value field sits inside an
 * {@code <obsgroup>} goes into one group obs of that grouping concept, a result whose value field
 * is at the top level stays at the top level. A field inside an {@code <includeIf>} on the
 * patient's gender counts only for patients of that gender. When the form has no value field for
 * the result concept, {@link #resolve(Encounter, Obs)} returns {@code null} and the caller keeps
 * its default.
 */
public class FormObsGroupResolver {
	
	private static final Log log = LogFactory.getLog(FormObsGroupResolver.class);
	
	private static final String HTML_FORM_SERVICE = "org.openmrs.module.htmlformentry.HtmlFormEntryService";
	
	private static final Map<String, CachedForm> CACHE = new ConcurrentHashMap<>();
	
	private static final Pattern GENDER_TEST = Pattern
	        .compile("\\(?\\s*\"?\\$!?\\{?patient(?:\\.person)?\\.gender\\}?\"?\\s*==\\s*[\"']([A-Za-z])[\"']\\s*\\)?");
	
	private static final String NO_GENDER = "";
	
	private final ConceptService conceptService;
	
	public FormObsGroupResolver(ConceptService conceptService) {
		this.conceptService = conceptService;
	}
	
	/**
	 * @return the placement the form expects, or {@code null} when the form gives no guidance
	 */
	public Placement resolve(Encounter encounter, Obs resultObs) {
		if (encounter == null || resultObs == null || resultObs.getConcept() == null || encounter.getForm() == null) {
			return null;
		}
		try {
			ParsedForm form = getParsedForm(encounter.getForm());
			if (form == null) {
				return null;
			}
			String gender = encounter.getPatient() == null ? null : encounter.getPatient().getGender();
			return select(form.forGender(gender), resultObs, encounter.getAllObs(false), encounter.getObsAtTopLevel(false));
		}
		catch (Exception e) {
			log.warn("Could not read the layout of form " + encounter.getForm().getUuid() + " : " + e);
			return null;
		}
	}
	
	ParsedForm getParsedForm(Form form) throws Exception {
		FormXml formXml = readFormXml(form);
		if (formXml == null || StringUtils.isBlank(formXml.xml)) {
			return null;
		}
		CachedForm cached = CACHE.get(form.getUuid());
		if (cached != null && cached.version.equals(formXml.version)) {
			return cached.form;
		}
		ParsedForm parsed = parse(formXml.xml);
		CACHE.put(form.getUuid(), new CachedForm(formXml.version, parsed));
		return parsed;
	}
	
	protected FormXml readFormXml(Form form) {
		try {
			Class<?> serviceClass = OpenmrsClassLoader.getInstance().loadClass(HTML_FORM_SERVICE);
			Object service = Context.getService(serviceClass);
			Object htmlForm = serviceClass.getMethod("getHtmlFormByForm", Form.class).invoke(service, form);
			if (htmlForm == null) {
				return null;
			}
			String xml = (String) htmlForm.getClass().getMethod("getXmlData").invoke(htmlForm);
			Date changed = (Date) htmlForm.getClass().getMethod("getDateChanged").invoke(htmlForm);
			if (changed == null) {
				changed = (Date) htmlForm.getClass().getMethod("getDateCreated").invoke(htmlForm);
			}
			return new FormXml(changed == null ? "" : String.valueOf(changed.getTime()), xml);
		}
		catch (ClassNotFoundException e) {
			log.debug("htmlformentry is not available, the form layout is not used for obs groups");
			return null;
		}
		catch (Exception e) {
			log.warn("Could not load the HTML form of form " + form.getUuid() + " : " + e);
			return null;
		}
	}
	
	ParsedForm parse(String xml) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setIgnoringComments(true);
		factory.setExpandEntityReferences(false);
		setFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
		setFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
		setFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
		DocumentBuilder builder = factory.newDocumentBuilder();
		Document document = builder.parse(new InputSource(new StringReader(xml.replace("&nbsp;", "&#160;"))));
		ParsedForm form = new ParsedForm();
		walk(document.getDocumentElement(), null, -1, form, new HashMap<String, Integer>(), null);
		return form;
	}
	
	Placement select(ParsedForm form, Obs resultObs, Collection<Obs> encounterObs, Collection<Obs> topLevelObs) {
		Integer conceptId = resultObs.getConcept().getConceptId();
		List<FormObsElement> valueFields = form.valueFields(conceptId);
		if (valueFields.isEmpty()) {
			return null;
		}
		for (Obs master : findMasters(form, conceptId, resultObs, encounterObs)) {
			Integer context = master.getObsGroup() == null ? null : master.getObsGroup().getConcept().getConceptId();
			FormObsElement masterElement = form.firstMaster(conceptId, context);
			if (masterElement == null) {
				continue;
			}
			FormObsElement field = form.firstValueFieldAfter(conceptId, masterElement.position);
			if (field == null) {
				field = valueFields.get(0);
			}
			if (field.groupConceptId == null) {
				return Placement.topLevel();
			}
			if (field.groupIndex >= 0 && field.groupIndex == masterElement.groupIndex && master.getObsGroup() != null) {
				if (hasMember(master.getObsGroup(), conceptId, resultObs)) {
					continue;
				}
				return Placement.existingGroup(master.getObsGroup());
			}
			return groupPlacement(form, field, conceptId, resultObs, topLevelObs);
		}
		FormObsElement field = valueFields.get(0);
		if (field.groupConceptId == null) {
			return Placement.topLevel();
		}
		return groupPlacement(form, field, conceptId, resultObs, topLevelObs);
	}
	
	private Placement groupPlacement(ParsedForm form, FormObsElement field, Integer conceptId, Obs resultObs,
	        Collection<Obs> topLevelObs) {
		Set<Integer> allowed = form.groupMembers.get(field.groupIndex);
		if (topLevelObs != null) {
			for (Obs candidate : topLevelObs) {
				if (candidate == resultObs || candidate.getConcept() == null || !candidate.isObsGrouping()
				        || !field.groupConceptId.equals(candidate.getConcept().getConceptId())) {
					continue;
				}
				if (!hasMember(candidate, conceptId, resultObs) && membersAllowed(candidate, allowed, resultObs)) {
					return Placement.existingGroup(candidate);
				}
			}
		}
		return Placement.newGroup(field.groupConceptId);
	}
	
	private List<Obs> findMasters(ParsedForm form, Integer conceptId, Obs resultObs, Collection<Obs> encounterObs) {
		Set<Integer> masterQuestions = form.masterQuestions(conceptId);
		List<Obs> masters = new ArrayList<>();
		if (encounterObs == null || masterQuestions.isEmpty()) {
			return masters;
		}
		for (Obs obs : encounterObs) {
			if (obs == resultObs || Boolean.TRUE.equals(obs.getVoided()) || obs.getConcept() == null
			        || obs.getValueCoded() == null) {
				continue;
			}
			if (conceptId.equals(obs.getValueCoded().getConceptId())
			        && masterQuestions.contains(obs.getConcept().getConceptId())) {
				masters.add(obs);
			}
		}
		masters.sort(Comparator.comparing(Obs::getObsId, Comparator.nullsLast(Comparator.naturalOrder())));
		return masters;
	}
	
	private static boolean hasMember(Obs group, Integer conceptId, Obs resultObs) {
		for (Obs member : group.getGroupMembers(false)) {
			if (member != resultObs && member.getConcept() != null && conceptId.equals(member.getConcept().getConceptId())) {
				return true;
			}
		}
		return false;
	}
	
	private static boolean membersAllowed(Obs group, Set<Integer> allowed, Obs resultObs) {
		for (Obs member : group.getGroupMembers(false)) {
			if (member == resultObs) {
				continue;
			}
			if (allowed == null || member.getConcept() == null || !allowed.contains(member.getConcept().getConceptId())) {
				return false;
			}
		}
		return true;
	}
	
	private void walk(Element element, Integer groupConceptId, int groupIndex, ParsedForm form, Map<String, Integer> refs,
	        String gender) {
		Integer currentGroup = groupConceptId;
		int currentIndex = groupIndex;
		String currentGender = gender;
		if ("includeIf".equals(element.getTagName())) {
			Matcher matcher = GENDER_TEST.matcher(element.getAttribute("velocityTest").trim());
			if (matcher.matches()) {
				String required = matcher.group(1).toUpperCase();
				currentGender = gender == null || gender.equals(required) ? required : NO_GENDER;
			}
		} else if ("obsgroup".equals(element.getTagName())) {
			currentGroup = resolveConcept(element.getAttribute("groupingConceptId"), refs);
			currentIndex = form.groupCount++;
			form.groupMembers.put(currentIndex, new HashSet<Integer>());
		} else if ("obs".equals(element.getTagName())) {
			Integer conceptId = resolveConcept(element.getAttribute("conceptId"), refs);
			if (conceptId != null) {
				Integer answerConceptId = resolveConcept(element.getAttribute("answerConceptId"), refs);
				form.elements.add(new FormObsElement(form.elements.size(), conceptId, answerConceptId, currentGroup,
				        currentIndex, currentGender));
				if (currentIndex >= 0) {
					form.groupMembers.get(currentIndex).add(conceptId);
				}
			}
		}
		NodeList children = element.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			Node child = children.item(i);
			if (child.getNodeType() == Node.ELEMENT_NODE) {
				walk((Element) child, currentGroup, currentIndex, form, refs, currentGender);
			}
		}
	}
	
	Integer resolveConcept(String reference, Map<String, Integer> refs) {
		if (StringUtils.isBlank(reference)) {
			return null;
		}
		String ref = reference.trim();
		if (refs.containsKey(ref)) {
			return refs.get(ref);
		}
		Concept concept = null;
		try {
			int colon = ref.indexOf(':');
			if (colon > 0) {
				concept = conceptService.getConceptByMapping(ref.substring(colon + 1).trim(),
				    ref.substring(0, colon).trim());
			} else if (StringUtils.isNumeric(ref)) {
				concept = conceptService.getConcept(Integer.valueOf(ref));
			} else {
				concept = conceptService.getConceptByUuid(ref);
			}
		}
		catch (Exception e) {
			log.debug("Could not resolve concept reference " + ref + " : " + e);
		}
		Integer id = concept == null ? null : concept.getConceptId();
		refs.put(ref, id);
		return id;
	}
	
	private static void setFeature(DocumentBuilderFactory factory, String feature, boolean value) {
		try {
			factory.setFeature(feature, value);
		}
		catch (Exception e) {
			log.debug("XML parser feature " + feature + " is not supported");
		}
	}
	
	static void clearCache() {
		CACHE.clear();
	}
	
	public static class Placement {
		
		private final boolean topLevel;
		
		private final Obs existingGroup;
		
		private final Integer groupConceptId;
		
		private Placement(boolean topLevel, Obs existingGroup, Integer groupConceptId) {
			this.topLevel = topLevel;
			this.existingGroup = existingGroup;
			this.groupConceptId = groupConceptId;
		}
		
		static Placement topLevel() {
			return new Placement(true, null, null);
		}
		
		static Placement existingGroup(Obs group) {
			return new Placement(false, group, group.getConcept().getConceptId());
		}
		
		static Placement newGroup(Integer groupConceptId) {
			return new Placement(false, null, groupConceptId);
		}
		
		public boolean isTopLevel() {
			return topLevel;
		}
		
		public Obs getExistingGroup() {
			return existingGroup;
		}
		
		public Integer getGroupConceptId() {
			return groupConceptId;
		}
	}
	
	static class FormObsElement {
		
		final int position;
		
		final Integer conceptId;
		
		final Integer answerConceptId;
		
		final Integer groupConceptId;
		
		final int groupIndex;
		
		final String gender;
		
		FormObsElement(int position, Integer conceptId, Integer answerConceptId, Integer groupConceptId, int groupIndex,
		    String gender) {
			this.position = position;
			this.conceptId = conceptId;
			this.answerConceptId = answerConceptId;
			this.groupConceptId = groupConceptId;
			this.groupIndex = groupIndex;
			this.gender = gender;
		}
		
		boolean isMaster() {
			return answerConceptId != null;
		}
	}
	
	static class ParsedForm {
		
		final List<FormObsElement> elements = new ArrayList<>();
		
		final Map<Integer, Set<Integer>> groupMembers = new HashMap<>();
		
		int groupCount = 0;
		
		/**
		 * @return the fields the form shows a patient of this gender: a field inside an {@code <includeIf>}
		 *         on the patient's gender is left out for other genders
		 */
		ParsedForm forGender(String gender) {
			ParsedForm shown = new ParsedForm();
			shown.groupMembers.putAll(groupMembers);
			shown.groupCount = groupCount;
			for (FormObsElement element : elements) {
				if (element.gender == null || element.gender.equalsIgnoreCase(gender)) {
					shown.elements.add(element);
				}
			}
			return shown;
		}
		
		List<FormObsElement> valueFields(Integer conceptId) {
			List<FormObsElement> fields = new ArrayList<>();
			for (FormObsElement element : elements) {
				if (!element.isMaster() && conceptId.equals(element.conceptId)) {
					fields.add(element);
				}
			}
			return fields;
		}
		
		Set<Integer> masterQuestions(Integer conceptId) {
			Set<Integer> questions = new HashSet<>();
			for (FormObsElement element : elements) {
				if (element.isMaster() && conceptId.equals(element.answerConceptId)) {
					questions.add(element.conceptId);
				}
			}
			return questions;
		}
		
		FormObsElement firstMaster(Integer conceptId, Integer groupConceptId) {
			for (FormObsElement element : elements) {
				if (element.isMaster() && conceptId.equals(element.answerConceptId)
				        && Objects.equals(groupConceptId, element.groupConceptId)) {
					return element;
				}
			}
			return null;
		}
		
		FormObsElement firstValueFieldAfter(Integer conceptId, int position) {
			for (FormObsElement element : elements) {
				if (element.position > position && !element.isMaster() && conceptId.equals(element.conceptId)) {
					return element;
				}
			}
			return null;
		}
	}
	
	protected static class FormXml {
		
		final String version;
		
		final String xml;
		
		public FormXml(String version, String xml) {
			this.version = version;
			this.xml = xml;
		}
	}
	
	private static class CachedForm {
		
		final String version;
		
		final ParsedForm form;
		
		CachedForm(String version, ParsedForm form) {
			this.version = version;
			this.form = form;
		}
	}
}
