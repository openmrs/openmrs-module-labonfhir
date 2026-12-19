package org.openmrs.module.labonfhir.api.scheduler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Task;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.openmrs.api.APIException;
import org.openmrs.module.fhir2.api.FhirTaskService;
import org.openmrs.module.labonfhir.api.service.LabOnFhirService;

@RunWith(MockitoJUnitRunner.class)
public class FetchTaskUpdatesImportTest {
	
	private static final String OPENMRS_TASK_UUID = "44fdc8ad-fe4d-499b-93a8-8a991c1d477e";
	
	private static final String HAEMOGLOBIN = "718-7";
	
	private static final String HAEMATOCRIT = "4544-3";
	
	@Mock
	private LabOnFhirService labOnFhirService;
	
	@Mock
	private FhirTaskService taskService;
	
	private final Map<String, Bundle> lisReports = new HashMap<>();
	
	private FetchTaskUpdates poll;
	
	@Before
	public void setup() {
		poll = new FetchTaskUpdates() {
			
			@Override
			Bundle fetchDiagnosticReport(String openelisDiagnosticReportUuid) {
				return lisReports.get(openelisDiagnosticReportUuid);
			}
		};
		poll.setLabOnFhirService(labOnFhirService);
		poll.setTaskService(taskService);
	}
	
	@Test
	public void aReportThatFailsToImportDoesNotStopTheTasksOtherReports() {
		lisReport("dr-hb", HAEMOGLOBIN);
		lisReport("dr-hct", HAEMATOCRIT);
		Task openmrsTask = openmrsTask();
		when(labOnFhirService.importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), argThat(isReport("dr-hb")), anyList()))
		        .thenThrow(new APIException("translation failed"));
		when(labOnFhirService.importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), argThat(isReport("dr-hct")), anyList()))
		        .thenReturn(imported("mrs-hct", HAEMATOCRIT));
		
		FetchTaskUpdates.ImportOutcome outcome = poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb", "dr-hct"),
		    openmrsTask);
		
		assertTrue(outcome.failed);
		assertTrue(outcome.imported);
		assertEquals(1, openmrsTask.getOutput().size());
		assertEquals("mrs-hct", ((Reference) openmrsTask.getOutputFirstRep().getValue()).getReference());
	}
	
	@Test
	public void twoOutputsNamingTheSameCodeImportOnce() {
		lisReport("dr-hb", HAEMOGLOBIN);
		lisReport("dr-hb-again", HAEMOGLOBIN);
		when(labOnFhirService.importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), any(), anyList()))
		        .thenReturn(imported("mrs-hb", HAEMOGLOBIN));
		
		poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb", "dr-hb-again"), openmrsTask());
		
		verify(labOnFhirService, times(1)).importDiagnosticReport(any(), any(), any(), anyList());
	}
	
	@Test
	public void aReportAlreadyRecordedOnTheTaskIsNotImportedAgain() {
		lisReport("dr-hb", HAEMOGLOBIN);
		Task openmrsTask = openmrsTask();
		openmrsTask.addOutput().setType(loinc(HAEMOGLOBIN)).setValue(new Reference("mrs-hb"));
		
		FetchTaskUpdates.ImportOutcome outcome = poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb"), openmrsTask);
		
		assertFalse(outcome.imported);
		assertFalse(outcome.failed);
		verify(labOnFhirService, never()).importDiagnosticReport(any(), any(), any(), anyList());
	}
	
	@Test
	public void theReportsObservationsGoToTheImport() {
		Bundle bundle = lisReport("dr-hb", HAEMOGLOBIN);
		Observation result = new Observation();
		result.setId("obs-hb");
		bundle.addEntry().setResource(result);
		when(labOnFhirService.importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), any(), anyList()))
		        .thenReturn(imported("mrs-hb", HAEMOGLOBIN));
		
		poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb"), openmrsTask());
		
		verify(labOnFhirService).importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), argThat(isReport("dr-hb")),
		    argThat((List<Observation> observations) -> observations.size() == 1
		            && "obs-hb".equals(observations.get(0).getIdElement().getIdPart())));
	}
	
	@Test
	public void aFailedImportKeepsThePollWindowSoTheTaskIsReadAgain() {
		lisReport("dr-hb", HAEMOGLOBIN);
		lisReport("dr-hct", HAEMATOCRIT);
		when(taskService.get(OPENMRS_TASK_UUID)).thenReturn(openmrsTask());
		when(labOnFhirService.importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), argThat(isReport("dr-hb")), anyList()))
		        .thenThrow(new APIException("translation failed"));
		when(labOnFhirService.importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), argThat(isReport("dr-hct")), anyList()))
		        .thenReturn(imported("mrs-hct", HAEMATOCRIT));
		
		assertFalse(poll.updateTasksInBundle(Collections.singletonList(completedLisTask("dr-hb", "dr-hct"))));
		verify(taskService).update(eq(OPENMRS_TASK_UUID), argThat(task -> task.getOutput().size() == 1));
	}
	
	@Test
	public void anImportedReportMovesThePollWindowAndCompletesTheTask() {
		lisReport("dr-hb", HAEMOGLOBIN);
		when(taskService.get(OPENMRS_TASK_UUID)).thenReturn(openmrsTask());
		when(labOnFhirService.importDiagnosticReport(any(), any(), any(), anyList()))
		        .thenReturn(imported("mrs-hb", HAEMOGLOBIN));
		
		assertTrue(poll.updateTasksInBundle(Collections.singletonList(completedLisTask("dr-hb"))));
		verify(taskService).update(eq(OPENMRS_TASK_UUID),
		    argThat(task -> task.getStatus() == Task.TaskStatus.COMPLETED && task.getOutput().size() == 1));
	}
	
	private Bundle lisReport(String id, String loincCode) {
		DiagnosticReport report = new DiagnosticReport();
		report.setId(id);
		report.setCode(loinc(loincCode));
		Bundle bundle = new Bundle();
		bundle.addEntry().setResource(report);
		lisReports.put(id, bundle);
		return bundle;
	}
	
	private static DiagnosticReport imported(String id, String loincCode) {
		DiagnosticReport report = new DiagnosticReport();
		report.setId(id);
		report.setCode(loinc(loincCode));
		return report;
	}
	
	private static CodeableConcept loinc(String code) {
		CodeableConcept concept = new CodeableConcept();
		concept.addCoding().setSystem("http://loinc.org").setCode(code);
		return concept;
	}
	
	private static Task openmrsTask() {
		Task task = new Task();
		task.setId(OPENMRS_TASK_UUID);
		task.setStatus(Task.TaskStatus.REQUESTED);
		return task;
	}
	
	private static List<Task.TaskOutputComponent> outputs(String... reportIds) {
		Task task = new Task();
		for (String id : reportIds) {
			task.addOutput().setValue(new Reference("DiagnosticReport/" + id));
		}
		return task.getOutput();
	}
	
	private static Bundle completedLisTask(String... reportIds) {
		Task lisTask = new Task();
		lisTask.setId("lis-task");
		lisTask.addIdentifier().setValue(OPENMRS_TASK_UUID);
		lisTask.setStatus(Task.TaskStatus.COMPLETED);
		lisTask.setOutput(outputs(reportIds));
		Bundle bundle = new Bundle();
		bundle.addEntry().setResource(lisTask);
		return bundle;
	}
	
	private static org.mockito.ArgumentMatcher<DiagnosticReport> isReport(String id) {
		return report -> report != null && id.equals(report.getIdElement().getIdPart());
	}
}
