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

import java.util.Arrays;
import java.util.Collections;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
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
	public void aCodedResultIsHeldWhenItSharesACodingAndNotOtherwise() {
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
		
		service.replaceResults("mrs-report", openmrsTask(), corrected,
		    Collections.singletonList(lisResult(quantity(131, "g/l"))));
		
		verify(observationService).create(argThat(created -> "Encounter/enc-1".equals(created.getEncounter().getReference())
		        && ("ServiceRequest/" + OPENMRS_ORDER_UUID).equals(created.getBasedOnFirstRep().getReference())));
		verify(observationService).delete("mrs-obs");
		verify(diagnosticReportService).update(eq("mrs-report"),
		    argThat(report -> report.getResult().size() == 1
		            && "Observation/mrs-obs-2".equals(report.getResultFirstRep().getReference())
		            && report.getStatus() == DiagnosticReport.DiagnosticReportStatus.FINAL));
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
		CodeableConcept code = loinc("718-7");
		code.addCoding().setCode("21AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
		result.setCode(code);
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
