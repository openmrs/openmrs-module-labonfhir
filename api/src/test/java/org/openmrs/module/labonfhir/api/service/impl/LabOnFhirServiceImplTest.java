package org.openmrs.module.labonfhir.api.service.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Task;
import org.hl7.fhir.r4.model.Type;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.openmrs.api.APIException;
import org.openmrs.module.fhir2.api.FhirDiagnosticReportService;
import org.openmrs.module.fhir2.api.FhirObservationService;
import org.openmrs.module.fhir2.api.FhirTaskService;
import org.openmrs.module.labonfhir.api.LabConcepts;

@RunWith(MockitoJUnitRunner.class)
public class LabOnFhirServiceImplTest {
	
	private static final String OPENMRS_TASK_UUID = "44fdc8ad-fe4d-499b-93a8-8a991c1d477e";
	
	private static final String OPENMRS_ORDER_UUID = "d74a9a85-c408-4298-87a9-8643da847e5e";
	
	private static final String LIS_REQUEST_UUID = "5b1f9c3e-2d4a-4f6b-8e7c-9a0b1c2d3e4f";
	
	private static final String LIS_REPORT_UUID = "8f0d6c2a-61b4-4e0c-9a57-2f1d3c4b5a69";
	
	private static final String LIS_REPORT_AS_READ = "http://fhir.openelis.org:8080/fhir/DiagnosticReport/" + LIS_REPORT_UUID
	        + "/_history/2";
	
	@Mock
	private FhirObservationService observationService;
	
	@Mock
	private FhirDiagnosticReportService diagnosticReportService;
	
	@Mock
	private FhirTaskService taskService;
	
	private LabOnFhirServiceImpl service;
	
	@Before
	public void setup() {
		service = new LabOnFhirServiceImpl();
		service.observationService = observationService;
		service.diagnosticReportService = diagnosticReportService;
		service.taskService = taskService;
		service.conceptTranslator = new LabConcepts();
	}
	
	@Test
	public void importsTheReportWithItsResultsUnderAnOpenmrsUuidAndRecordsItOnTheTask() {
		when(observationService.create(any())).thenReturn(withId(new Observation(), "mrs-obs"));
		when(diagnosticReportService.create(any()))
		        .thenAnswer(call -> withId(((DiagnosticReport) call.getArgument(0)).copy(), "mrs-report"));
		Task openmrsTask = openmrsTask();
		
		DiagnosticReport imported = service.importDiagnosticReport(OPENMRS_TASK_UUID, openmrsTask, lisReport(),
		    Collections.singletonList(new Observation()));
		
		verify(diagnosticReportService).create(
		    argThat(report -> !report.hasId() && "Observation/mrs-obs".equals(report.getResultFirstRep().getReference())
		            && "Encounter/enc-1".equals(report.getEncounter().getReference())));
		verify(taskService).update(eq(OPENMRS_TASK_UUID),
		    argThat(task -> task.getOutput().size() == 1
		            && "mrs-report".equals(((Reference) task.getOutputFirstRep().getValue()).getReference())
		            && "718-7".equals(task.getOutputFirstRep().getType().getCodingFirstRep().getCode())));
		assertEquals("mrs-report", imported.getIdElement().getIdPart());
		assertTrue("the poll's Task changes only once the import succeeded", openmrsTask.getOutput().isEmpty());
	}
	
	@Test
	public void theReportIsBasedOnTheOpenmrsOrderInsteadOfTheLisRequest() {
		when(observationService.create(any())).thenReturn(withId(new Observation(), "mrs-obs"));
		when(diagnosticReportService.create(any()))
		        .thenAnswer(call -> withId(((DiagnosticReport) call.getArgument(0)).copy(), "mrs-report"));
		
		service.importDiagnosticReport(OPENMRS_TASK_UUID, openmrsTask(), lisReport(),
		    Collections.singletonList(new Observation()));
		
		verify(diagnosticReportService).create(argThat(report -> report.getBasedOn().size() == 1
		        && ("ServiceRequest/" + OPENMRS_ORDER_UUID).equals(report.getBasedOnFirstRep().getReference())));
	}
	
	@Test
	public void aReportThatCannotBeCreatedLeavesTheTaskUnchanged() {
		when(observationService.create(any())).thenReturn(withId(new Observation(), "mrs-obs"));
		when(diagnosticReportService.create(any())).thenThrow(new APIException("could not save"));
		Task openmrsTask = openmrsTask();
		
		assertThrows(APIException.class, () -> service.importDiagnosticReport(OPENMRS_TASK_UUID, openmrsTask, lisReport(),
		    Collections.singletonList(new Observation())));
		
		verify(taskService, never()).update(any(), any());
		assertTrue(openmrsTask.getOutput().isEmpty());
	}
	
	@Test
	public void holdsResultsWhenEachLisResultHasAnOpenmrsResultWithTheSameCodeAndValue() {
		openmrsReportWith(openmrsResult("mrs-obs", quantity(128.0, "g/l")));
		
		assertTrue(service.holdsResults("mrs-report", Collections.singletonList(lisResult(quantity(128, "g/L")))));
	}
	
	@Test
	public void aCorrectedValueIsNotHeld() {
		openmrsReportWith(openmrsResult("mrs-obs", quantity(128, "g/l")));
		
		assertFalse(service.holdsResults("mrs-report", Collections.singletonList(lisResult(quantity(131, "g/l")))));
	}
	
	@Test
	public void aResultOfAnotherConceptWithTheSameValueIsNotHeld() {
		openmrsReportWith(openmrsResult("mrs-obs", quantity(128, "g/l")));
		Observation haematocrit = lisResult(quantity(128, "g/l"));
		haematocrit.setCode(loinc("4544-3"));
		
		assertFalse(service.holdsResults("mrs-report", Collections.singletonList(haematocrit)));
	}
	
	@Test
	public void aConceptOpenmrsReadsBackUnderAnotherLoincCodeIsHeldWithTheSameValue() {
		Observation troponin = openmrsResult("mrs-obs", quantity(0.04, "ng/ml"));
		troponin.setCode(readBack(LabConcepts.TROPONIN, "10839-9"));
		openmrsReportWith(troponin);
		Observation sent = lisResult(quantity(0.04, "ng/mL"));
		sent.setCode(loinc("42757-5"));
		Observation corrected = lisResult(quantity(0.06, "ng/mL"));
		corrected.setCode(loinc("42757-5"));
		
		assertTrue(service.holdsResults("mrs-report", Collections.singletonList(sent)));
		assertFalse(service.holdsResults("mrs-report", Collections.singletonList(corrected)));
	}
	
	@Test
	public void aCodedResultIsComparedByTheConceptItsAnswerStandsFor() {
		CodeableConcept positive = new CodeableConcept();
		positive.addCoding().setCode(LabConcepts.POSITIVE);
		openmrsReportWith(openmrsResult("mrs-obs", positive));
		
		assertTrue(service.holdsResults("mrs-report", Collections.singletonList(lisResult(coded("LA6576-8", null)))));
		assertFalse(service.holdsResults("mrs-report", Collections.singletonList(lisResult(coded("LA6577-6", null)))));
	}
	
	@Test
	public void aTextResultIsHeldWhenItsTextIsTheSame() {
		openmrsReportWith(openmrsResult("mrs-obs", new StringType("Reactive")));
		
		assertTrue(service.holdsResults("mrs-report", Collections.singletonList(lisResult(new StringType("Reactive")))));
		assertFalse(
		    service.holdsResults("mrs-report", Collections.singletonList(lisResult(new StringType("Non reactive")))));
	}
	
	@Test
	public void aNumberIsHeldWhateverItsScale() {
		openmrsReportWith(openmrsResult("mrs-obs", new Quantity().setValue(new BigDecimal("128.00"))));
		
		assertTrue(service.holdsResults("mrs-report",
		    Collections.singletonList(lisResult(new Quantity().setValue(new BigDecimal("128"))))));
	}
	
	@Test
	public void codesShareACodingOnlyInTheSameSystem() {
		CodeableConcept snomed = new CodeableConcept();
		snomed.addCoding().setSystem("http://snomed.info/sct").setCode("718-7");
		
		assertFalse(LabOnFhirServiceImpl.sharesCoding(snomed, loinc("718-7")));
		assertTrue(LabOnFhirServiceImpl.sharesCoding(loinc("718-7"), loinc("718-7")));
	}
	
	@Test
	public void aLisReportWithFewerResultsThanOpenmrsHoldsIsNotHeld() {
		Observation haematocrit = openmrsResult("mrs-obs-hct", quantity(0.4, null));
		haematocrit.setCode(readBack(LabConcepts.HAEMATOCRIT, "4544-3"));
		openmrsReportWith(openmrsResult("mrs-obs", quantity(128, "g/l")), haematocrit);
		
		assertFalse(service.holdsResults("mrs-report", Collections.singletonList(lisResult(quantity(128, "g/l")))));
	}
	
	@Test
	public void anUnmappedCodedResultIsHeldWhenItSharesACodingAndNotOtherwise() {
		openmrsReportWith(openmrsResult("mrs-obs", coded("LA11882-0", "1301AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")));
		
		assertTrue(service.holdsResults("mrs-report", Collections.singletonList(lisResult(coded("LA11882-0", null)))));
		assertFalse(service.holdsResults("mrs-report", Collections.singletonList(lisResult(coded("LA11883-8", null)))));
	}
	
	@Test
	public void aLisResultOpenmrsDoesNotHoldIsNotHeld() {
		openmrsReportWith(openmrsResult("mrs-obs", quantity(128, "g/l")));
		Observation hematocrit = lisResult(quantity(0.4, null));
		hematocrit.setCode(loinc("4544-3"));
		
		assertFalse(service.holdsResults("mrs-report", Arrays.asList(lisResult(quantity(128, "g/l")), hematocrit)));
	}
	
	@Test
	public void replacingResultsVoidsTheOldOnesAndPointsTheReportAtTheNewOnes() {
		openmrsReportWith(openmrsResult("mrs-obs", quantity(128, "g/l")));
		when(observationService.create(any())).thenReturn(withId(new Observation(), "mrs-obs-2"));
		when(diagnosticReportService.update(eq("mrs-report"), any())).thenAnswer(call -> call.getArgument(1));
		DiagnosticReport corrected = lisReport();
		corrected.setStatus(DiagnosticReport.DiagnosticReportStatus.FINAL);
		Date issued = new Date(1797700000000L);
		corrected.setIssued(issued);
		
		service.replaceResults("mrs-report", openmrsTask(), corrected,
		    Collections.singletonList(lisResult(quantity(131, "g/l"))));
		
		verify(observationService).create(argThat(created -> "Encounter/enc-1".equals(created.getEncounter().getReference())
		        && ("ServiceRequest/" + OPENMRS_ORDER_UUID).equals(created.getBasedOnFirstRep().getReference())));
		verify(observationService).delete("mrs-obs");
		verify(diagnosticReportService).update(eq("mrs-report"),
		    argThat(report -> report.getResult().size() == 1
		            && "Observation/mrs-obs-2".equals(report.getResultFirstRep().getReference())
		            && report.getStatus() == DiagnosticReport.DiagnosticReportStatus.FINAL
		            && issued.equals(report.getIssued())));
		verify(taskService, never()).update(any(), any());
	}
	
	@Test
	public void aReplacementWhoseNewResultCannotBeSavedKeepsTheOldResults() {
		openmrsReportWith(openmrsResult("mrs-obs", quantity(128, "g/l")));
		when(observationService.create(any())).thenThrow(new APIException("could not save"));
		
		assertThrows(APIException.class, () -> service.replaceResults("mrs-report", openmrsTask(), lisReport(),
		    Collections.singletonList(lisResult(quantity(131, "g/l")))));
		
		verify(observationService, never()).delete(any());
		verify(diagnosticReportService, never()).update(any(), any());
	}
	
	private void openmrsReportWith(Observation... results) {
		DiagnosticReport report = withId(new DiagnosticReport(), "mrs-report");
		report.addBasedOn(new Reference("ServiceRequest/" + OPENMRS_ORDER_UUID));
		for (Observation result : results) {
			report.addResult(new Reference("Observation/" + result.getIdElement().getIdPart()));
			when(observationService.get(result.getIdElement().getIdPart())).thenReturn(result);
		}
		when(diagnosticReportService.get("mrs-report")).thenReturn(report);
	}
	
	private static Observation openmrsResult(String uuid, Type value) {
		Observation result = withId(new Observation(), uuid);
		result.setCode(readBack(LabConcepts.HAEMOGLOBIN, "718-7"));
		result.setValue(value);
		return result;
	}
	
	private static Observation lisResult(Type value) {
		Observation result = new Observation();
		result.setCode(loinc("718-7"));
		result.setValue(value);
		return result;
	}
	
	private static Quantity quantity(double value, String unit) {
		Quantity quantity = new Quantity();
		quantity.setValue(value);
		quantity.setUnit(unit);
		return quantity;
	}
	
	private static CodeableConcept coded(String loincAnswer, String conceptUuid) {
		CodeableConcept answer = new CodeableConcept();
		answer.addCoding().setSystem("http://loinc.org").setCode(loincAnswer);
		if (conceptUuid != null) {
			answer.addCoding().setCode(conceptUuid);
		}
		return answer;
	}
	
	/** A concept as fhir2 reads it back: its uuid first, then one LOINC code. */
	private static CodeableConcept readBack(String conceptUuid, String loincCode) {
		CodeableConcept concept = new CodeableConcept();
		concept.addCoding().setCode(conceptUuid);
		concept.addCoding().setSystem("http://loinc.org").setCode(loincCode);
		return concept;
	}
	
	private static CodeableConcept loinc(String code) {
		CodeableConcept concept = new CodeableConcept();
		concept.addCoding().setSystem("http://loinc.org").setCode(code);
		return concept;
	}
	
	private static DiagnosticReport lisReport() {
		DiagnosticReport report = new DiagnosticReport();
		report.setId(LIS_REPORT_AS_READ);
		report.addBasedOn(new Reference("ServiceRequest/" + LIS_REQUEST_UUID));
		CodeableConcept code = new CodeableConcept();
		code.addCoding().setSystem("http://loinc.org").setCode("718-7");
		report.setCode(code);
		return report;
	}
	
	private static Task openmrsTask() {
		Task task = new Task();
		task.setId(OPENMRS_TASK_UUID);
		task.setEncounter(new Reference("Encounter/enc-1"));
		task.addBasedOn(new Reference("ServiceRequest/" + OPENMRS_ORDER_UUID));
		return task;
	}
	
	private static <T extends org.hl7.fhir.r4.model.Resource> T withId(T resource, String id) {
		resource.setId(id);
		return resource;
	}
}
