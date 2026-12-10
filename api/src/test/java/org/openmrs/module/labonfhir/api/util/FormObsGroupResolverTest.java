package org.openmrs.module.labonfhir.api.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.Obs;
import org.openmrs.api.ConceptService;

public class FormObsGroupResolverTest {
	
	static final int MASTER_QUESTION = 1271;
	
	static final Map<String, Integer> UUIDS = new HashMap<>();
	
	static {
		UUIDS.put("deae71f5-3b96-4021-bb1b-fd8e142de506", 509165900);
		UUIDS.put("be98209e-a66c-448b-8ad1-69577bdc8b20", 509165891);
		UUIDS.put("c09e78cd-9447-4013-95a7-a8b3f4300b87", 509165999);
	}
	
	private FormObsGroupResolver resolver;
	
	private FormObsGroupResolver.ParsedForm form;
	
	private int nextObsId = 1;
	
	@Before
	public void setup() throws Exception {
		resolver = new FormObsGroupResolver(mockConceptService());
		form = resolver.parse(labFormXml());
	}
	
	static ConceptService mockConceptService() {
		ConceptService conceptService = mock(ConceptService.class);
		when(conceptService.getConceptByMapping(anyString(), eq("CIEL")))
		        .thenAnswer(invocation -> new Concept(Integer.valueOf((String) invocation.getArguments()[0])));
		when(conceptService.getConcept(any(Integer.class)))
		        .thenAnswer(invocation -> new Concept((Integer) invocation.getArguments()[0]));
		when(conceptService.getConceptByUuid(anyString())).thenAnswer(invocation -> {
			Integer id = UUIDS.get((String) invocation.getArguments()[0]);
			return id == null ? null : new Concept(id);
		});
		return conceptService;
	}
	
	static String labFormXml() {
		InputStream in = FormObsGroupResolverTest.class.getResourceAsStream("/htmlforms/labFormSample.xml");
		try (Scanner scanner = new Scanner(in, "UTF-8")) {
			return scanner.useDelimiter("\\A").next();
		}
	}
	
	@Test
	public void parse_shouldReadObsInDocumentOrderWithTheirObsgroupAndSkipComments() {
		assertThat(form.elements, hasSize(15));
		assertThat(form.valueFields(790), hasSize(1));
		assertThat(form.valueFields(790).get(0).groupConceptId, equalTo(161488));
		assertThat(form.valueFields(1040), hasSize(2));
		assertThat(form.valueFields(1040).get(0).groupConceptId, nullValue());
		assertThat(form.valueFields(1040).get(1).groupConceptId, equalTo(163628));
		assertThat(form.firstMaster(1040, 509165999), notNullValue());
		assertThat(form.valueFields(163677).get(1).groupConceptId, equalTo(509165891));
	}
	
	@Test
	public void select_shouldPutCreatinineInTheSingleObsgroupItsFormFieldUses() {
		Obs result = obs(790);
		Obs master = master(790, null);
		
		FormObsGroupResolver.Placement placement = resolver.select(form, result, list(master, result), list(master, result));
		
		assertThat(placement.isTopLevel(), is(false));
		assertThat(placement.getExistingGroup(), nullValue());
		assertThat(placement.getGroupConceptId(), equalTo(161488));
	}
	
	@Test
	public void select_shouldGroupAHemogramResultUnderTheFormGroupEvenWithoutAPanelSet() {
		Obs result = obs(1017);
		Obs master = master(1017, null);
		
		FormObsGroupResolver.Placement placement = resolver.select(form, result, list(master, result), list(master, result));
		
		assertThat(placement.isTopLevel(), is(false));
		assertThat(placement.getGroupConceptId(), equalTo(163700));
	}
	
	@Test
	public void select_shouldKeepAResultTopLevelWhenItsFormFieldIsTopLevel() {
		Obs result = obs(163432);
		Obs master = master(163432, null);
		
		FormObsGroupResolver.Placement placement = resolver.select(form, result, list(master, result), list(master, result));
		
		assertThat(placement.isTopLevel(), is(true));
	}
	
	@Test
	public void select_shouldFollowTheMasterTheOrderCameFromWhenAConceptHasTwoFields() {
		Obs result = obs(1040);
		Obs standaloneMaster = master(1040, null);
		
		FormObsGroupResolver.Placement standalone = resolver.select(form, result, list(standaloneMaster, result),
		    list(standaloneMaster, result));
		
		assertThat(standalone.isTopLevel(), is(true));
		
		Obs cdvGroup = group(509165999);
		Obs cdvMaster = master(1040, cdvGroup);
		
		FormObsGroupResolver.Placement cdv = resolver.select(form, result, list(cdvGroup, cdvMaster, result),
		    list(cdvGroup, result));
		
		assertThat(cdv.isTopLevel(), is(false));
		assertThat(cdv.getExistingGroup(), nullValue());
		assertThat(cdv.getGroupConceptId(), equalTo(163628));
	}
	
	@Test
	public void select_shouldJoinTheMasterGroupWhenTheFieldSharesTheMasterObsgroup() {
		Obs result = obs(163677);
		Obs specimen1 = group(509165900);
		Obs master1 = master(163677, specimen1);
		
		FormObsGroupResolver.Placement placement = resolver.select(form, result, list(specimen1, master1, result),
		    list(specimen1, result));
		
		assertThat(placement.getExistingGroup(), sameInstance(specimen1));
	}
	
	@Test
	public void select_shouldUseTheNextMasterGroupWhenTheFirstAlreadyHoldsAResult() {
		Obs specimen1 = group(509165900);
		Obs master1 = master(163677, specimen1);
		Obs earlierResult = obs(163677);
		specimen1.addGroupMember(earlierResult);
		Obs specimen2 = group(509165891);
		Obs master2 = master(163677, specimen2);
		Obs result = obs(163677);
		
		FormObsGroupResolver.Placement placement = resolver.select(form, result,
		    list(specimen1, master1, earlierResult, specimen2, master2, result), list(specimen1, specimen2, result));
		
		assertThat(placement.getExistingGroup(), sameInstance(specimen2));
	}
	
	@Test
	public void select_shouldNotReuseAGroupThatAlreadyHoldsTheConceptOrForeignMembers() {
		Obs result = obs(790);
		Obs master = master(790, null);
		Obs full = group(161488);
		full.addGroupMember(obs(790));
		Obs foreign = group(161488);
		foreign.addGroupMember(obs(887));
		
		FormObsGroupResolver.Placement placement = resolver.select(form, result, list(master, full, foreign, result),
		    list(master, full, foreign, result));
		
		assertThat(placement.getExistingGroup(), nullValue());
		assertThat(placement.getGroupConceptId(), equalTo(161488));
	}
	
	@Test
	public void select_shouldReuseAnExistingGroupWhoseMembersBelongToTheSameFormObsgroup() {
		Obs result = obs(163677);
		Obs specimen1 = group(509165900);
		Obs other = new Obs();
		other.setConcept(new Concept(MASTER_QUESTION));
		other.setValueCoded(new Concept(1065));
		specimen1.addGroupMember(other);
		
		FormObsGroupResolver.Placement placement = resolver.select(form, result, list(specimen1, other, result),
		    list(specimen1, result));
		
		assertThat(placement.getExistingGroup(), sameInstance(specimen1));
	}
	
	@Test
	public void select_shouldGiveNoPlacementForAConceptTheFormDoesNotShow() {
		Obs result = obs(99999);
		
		assertThat(resolver.select(form, result, list(result), list(result)), nullValue());
	}
	
	static final String GENDER_FORM = "<htmlform>" + "<includeIf velocityTest=\"($patient.person.gender=='F')\">"
	        + "<obs conceptId=\"CIEL:1271\" id=\"bacteries\" answerConceptId=\"CIEL:163645\"/>"
	        + "<obsgroup groupingConceptId=\"CIEL:161458\"><obs conceptId=\"CIEL:163645\"/></obsgroup>" + "</includeIf>"
	        + "<includeIf velocityTest=\"($patient.person.gender=='M')\">"
	        + "<obs conceptId=\"CIEL:1271\" id=\"bacteries\" answerConceptId=\"CIEL:163645\"/>"
	        + "<obsgroup groupingConceptId=\"CIEL:163652\"><obs conceptId=\"CIEL:163645\"/></obsgroup>" + "</includeIf>"
	        + "<includeIf velocityTest=\"$fn.globalProperty('labonfhir.openElisUrl') != ''\">"
	        + "<obs conceptId=\"CIEL:1271\" answerConceptId=\"CIEL:790\"/>"
	        + "<obsgroup groupingConceptId=\"CIEL:161488\"><obs conceptId=\"CIEL:790\"/></obsgroup>" + "</includeIf>"
	        + "</htmlform>";
	
	@Test
	public void select_shouldUseTheGroupOfTheFormBranchThatShowsForAMalePatient() throws Exception {
		FormObsGroupResolver.ParsedForm genderForm = resolver.parse(GENDER_FORM);
		Obs result = obs(163645);
		Obs master = master(163645, null);
		
		FormObsGroupResolver.Placement placement = resolver.select(genderForm.forGender("M"), result, list(master, result),
		    list(master, result));
		
		assertThat(placement.isTopLevel(), is(false));
		assertThat(placement.getGroupConceptId(), equalTo(163652));
	}
	
	@Test
	public void select_shouldUseTheGroupOfTheFormBranchThatShowsForAFemalePatient() throws Exception {
		FormObsGroupResolver.ParsedForm genderForm = resolver.parse(GENDER_FORM);
		Obs result = obs(163645);
		Obs master = master(163645, null);
		
		FormObsGroupResolver.Placement placement = resolver.select(genderForm.forGender("F"), result, list(master, result),
		    list(master, result));
		
		assertThat(placement.getGroupConceptId(), equalTo(161458));
	}
	
	@Test
	public void forGender_shouldKeepFieldsWhoseIncludeIfIsNotAboutGender() throws Exception {
		FormObsGroupResolver.ParsedForm genderForm = resolver.parse(GENDER_FORM);
		Obs result = obs(790);
		Obs master = master(790, null);
		
		FormObsGroupResolver.Placement placement = resolver.select(genderForm.forGender("M"), result, list(master, result),
		    list(master, result));
		
		assertThat(placement.getGroupConceptId(), equalTo(161488));
	}
	
	@Test
	public void forGender_shouldDropGenderBranchesWhenThePatientGenderIsUnknown() throws Exception {
		FormObsGroupResolver.ParsedForm genderForm = resolver.parse(GENDER_FORM);
		Obs result = obs(163645);
		
		assertThat(genderForm.forGender(null).valueFields(163645), hasSize(0));
		assertThat(resolver.select(genderForm.forGender(null), result, list(result), list(result)), nullValue());
	}
	
	@Test
	public void resolveConcept_shouldHandleMappingIdAndUuidReferences() {
		Map<String, Integer> refs = new HashMap<>();
		
		assertThat(resolver.resolveConcept("CIEL:790", refs), equalTo(790));
		assertThat(resolver.resolveConcept(" 1040 ", refs), equalTo(1040));
		assertThat(resolver.resolveConcept("c09e78cd-9447-4013-95a7-a8b3f4300b87", refs), equalTo(509165999));
		assertThat(resolver.resolveConcept("unknown-uuid", refs), nullValue());
		assertThat(resolver.resolveConcept("", refs), nullValue());
	}
	
	private Obs obs(int conceptId) {
		Obs obs = new Obs();
		obs.setObsId(nextObsId++);
		obs.setConcept(new Concept(conceptId));
		return obs;
	}
	
	private Obs master(int answerConceptId, Obs group) {
		Obs master = obs(MASTER_QUESTION);
		master.setValueCoded(new Concept(answerConceptId));
		if (group != null) {
			group.addGroupMember(master);
		}
		return master;
	}
	
	private Obs group(int conceptId) {
		return obs(conceptId);
	}
	
	private static List<Obs> list(Obs... obs) {
		List<Obs> list = new ArrayList<>();
		Collections.addAll(list, obs);
		return list;
	}
}
