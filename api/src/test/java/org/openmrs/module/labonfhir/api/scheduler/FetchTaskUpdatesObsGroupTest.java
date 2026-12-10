package org.openmrs.module.labonfhir.api.scheduler;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Scanner;

import org.hl7.fhir.r4.model.Observation;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.openmrs.Concept;
import org.openmrs.ConceptName;
import org.openmrs.ConceptSet;
import org.openmrs.Encounter;
import org.openmrs.Form;
import org.openmrs.Obs;
import org.openmrs.api.ConceptService;
import org.openmrs.api.ObsService;
import org.openmrs.module.fhir2.api.dao.FhirObservationDao;
import org.openmrs.module.labonfhir.LabOnFhirConfig;
import org.openmrs.module.labonfhir.api.util.FormObsGroupResolver;

public class FetchTaskUpdatesObsGroupTest {
	
	private static final String RESULT_UUID = "8c9a3a32-5c2e-4d63-9bd7-5c0d8c2f4e11";
	
	private FetchTaskUpdates fetchTaskUpdates;
	
	private ConceptService conceptService;
	
	private ObsService obsService;
	
	private FhirObservationDao observationDao;
	
	private Encounter encounter;
	
	@Before
	public void setup() {
		conceptService = mock(ConceptService.class);
		obsService = mock(ObsService.class);
		observationDao = mock(FhirObservationDao.class);
		LabOnFhirConfig config = mock(LabOnFhirConfig.class);
		when(config.createObsGroup()).thenReturn(true);
		when(conceptService.getConceptByMapping(anyString(), eq("CIEL")))
		        .thenAnswer(invocation -> new Concept(Integer.valueOf((String) invocation.getArguments()[0])));
		when(conceptService.getConcept(any(Integer.class)))
		        .thenAnswer(invocation -> new Concept((Integer) invocation.getArguments()[0]));
		
		final String xml = readLabForm();
		FormObsGroupResolver resolver = new FormObsGroupResolver(conceptService) {
			
			@Override
			protected FormXml readFormXml(Form form) {
				return new FormXml("1", xml);
			}
		};
		
		fetchTaskUpdates = new FetchTaskUpdates();
		fetchTaskUpdates.setConfig(config);
		fetchTaskUpdates.setConceptService(conceptService);
		fetchTaskUpdates.setObsService(obsService);
		fetchTaskUpdates.setObservationDao(observationDao);
		fetchTaskUpdates.setFormObsGroupResolver(resolver);
		
		encounter = new Encounter();
		encounter.setForm(new Form());
	}
	
	@Test
	public void createObsGroup_shouldSaveCreatinineOnceUnderItsFormGroupInsteadOfEveryPanelSet() {
		Obs result = resultObs(790);
		Obs master = new Obs();
		master.setObsId(1);
		master.setConcept(new Concept(1271));
		master.setValueCoded(new Concept(790));
		encounter.addObs(master);
		List<ConceptSet> panelSets = Arrays.asList(panelSet(161483, "Serum chemistry panel"),
		    panelSet(161488, "Renal function panel"), panelSet(162630, "Basic metabolic panel"));
		when(conceptService.getSetsContainingConcept(any(Concept.class))).thenReturn(panelSets);
		
		fetchTaskUpdates.createObsGroup(fhirObservation());
		
		ArgumentCaptor<Obs> saved = ArgumentCaptor.forClass(Obs.class);
		verify(obsService, times(1)).saveObs(saved.capture(), anyString());
		assertThat(saved.getValue().getConcept().getConceptId(), equalTo(161488));
		assertThat(saved.getValue().getGroupMembers(), hasItem(result));
		verify(conceptService, never()).getSetsContainingConcept(any(Concept.class));
	}
	
	@Test
	public void createObsGroup_shouldLeaveATopLevelFormFieldResultUngrouped() {
		Obs result = resultObs(163432);
		
		fetchTaskUpdates.createObsGroup(fhirObservation());
		
		verify(obsService, never()).saveObs(any(Obs.class), anyString());
		assertThat(result.getObsGroup(), nullValue());
	}
	
	@Test
	public void createObsGroup_shouldAddTheResultToTheMasterGroupWhenTheyShareAFormObsgroup() {
		Obs result = resultObs(163677);
		Obs specimen = new Obs();
		specimen.setObsId(2);
		specimen.setConcept(new Concept(509165900));
		Obs master = new Obs();
		master.setObsId(3);
		master.setConcept(new Concept(1271));
		master.setValueCoded(new Concept(163677));
		specimen.addGroupMember(master);
		encounter.addObs(specimen);
		encounter.addObs(master);
		when(conceptService.getConceptByUuid("deae71f5-3b96-4021-bb1b-fd8e142de506")).thenReturn(new Concept(509165900));
		
		fetchTaskUpdates.createObsGroup(fhirObservation());
		
		verify(obsService, times(1)).saveObs(eq(specimen), anyString());
		assertThat(result.getObsGroup(), sameInstance(specimen));
	}
	
	private static Observation fhirObservation() {
		Observation observation = new Observation();
		observation.setId(RESULT_UUID);
		return observation;
	}
	
	private Obs resultObs(int conceptId) {
		Obs result = new Obs();
		result.setObsId(100);
		result.setConcept(new Concept(conceptId));
		encounter.addObs(result);
		when(observationDao.get(RESULT_UUID)).thenReturn(result);
		return result;
	}
	
	private static ConceptSet panelSet(int setConceptId, String name) {
		Concept set = mock(Concept.class);
		when(set.getConceptId()).thenReturn(setConceptId);
		when(set.getName()).thenReturn(new ConceptName(name, Locale.ENGLISH));
		ConceptSet conceptSet = new ConceptSet();
		conceptSet.setConceptSet(set);
		return conceptSet;
	}
	
	private static String readLabForm() {
		InputStream in = FetchTaskUpdatesObsGroupTest.class.getResourceAsStream("/htmlforms/labFormSample.xml");
		try (Scanner scanner = new Scanner(in, "UTF-8")) {
			return scanner.useDelimiter("\\A").next();
		}
	}
}
