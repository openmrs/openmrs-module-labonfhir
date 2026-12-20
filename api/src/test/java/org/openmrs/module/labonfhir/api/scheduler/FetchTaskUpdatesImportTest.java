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

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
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
import org.openmrs.Order;
import org.openmrs.api.APIException;
import org.openmrs.api.OrderService;
import org.openmrs.module.fhir2.api.FhirDiagnosticReportService;
import org.openmrs.module.fhir2.api.FhirTaskService;
import org.openmrs.module.labonfhir.api.LabConcepts;
import org.openmrs.module.labonfhir.api.service.LabOnFhirService;

@RunWith(MockitoJUnitRunner.class)
public class FetchTaskUpdatesImportTest {
	
	private static final String OPENMRS_TASK_UUID = "44fdc8ad-fe4d-499b-93a8-8a991c1d477e";
	
	private static final String HAEMOGLOBIN = "718-7";
	
	private static final String HAEMATOCRIT = "4544-3";
	
	private static final String ORDER_UUID = "d74a9a85-1c6e-4b2a-9f53-3c0e8f1b2a47";
	
	private static final long HOUR = 60L * 60L * 1000L;
	
	private static final Date NOW = new Date(1797700000000L);
	
	@Mock
	private LabOnFhirService labOnFhirService;
	
	@Mock
	private FhirTaskService taskService;
	
	@Mock
	private OrderService orderService;
	
	@Mock
	private FhirDiagnosticReportService diagnosticReportService;
	
	private final Map<String, Bundle> lisReports = new HashMap<>();
	
	private FetchTaskUpdates poll;
	
	@Before
	public void setup() {
		poll = new FetchTaskUpdates() {
			
			@Override
			Bundle fetchDiagnosticReport(String openelisDiagnosticReportUuid) {
				return lisReports.get(openelisDiagnosticReportUuid);
			}
			
			@Override
			Date now() {
				return NOW;
			}
		};
		poll.setLabOnFhirService(labOnFhirService);
		poll.setTaskService(taskService);
		poll.orderService = orderService;
		poll.conceptTranslator = new LabConcepts();
		poll.diagnosticReportService = diagnosticReportService;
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
		recordOn(openmrsTask, loinc(HAEMOGLOBIN), "mrs-hb");
		when(labOnFhirService.holdsResults(eq("mrs-hb"), anyList())).thenReturn(true);
		
		FetchTaskUpdates.ImportOutcome outcome = poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb"), openmrsTask);
		
		assertFalse(outcome.imported);
		assertFalse(outcome.failed);
		verify(labOnFhirService, never()).importDiagnosticReport(any(), any(), any(), anyList());
		verify(labOnFhirService, never()).replaceResults(any(), any(), any(), anyList());
	}
	
	@Test
	public void aRecordedReportWhoseResultsTheLisCorrectedIsReplaced() {
		lisReport("dr-hb", HAEMOGLOBIN);
		Task openmrsTask = openmrsTask();
		recordOn(openmrsTask, loinc(HAEMOGLOBIN), "mrs-hb");
		when(labOnFhirService.holdsResults(eq("mrs-hb"), anyList())).thenReturn(false);
		
		FetchTaskUpdates.ImportOutcome outcome = poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb"), openmrsTask);
		
		assertTrue(outcome.imported);
		assertFalse(outcome.failed);
		verify(labOnFhirService).replaceResults(eq("mrs-hb"), any(), argThat(isReport("dr-hb")), anyList());
		verify(labOnFhirService, never()).importDiagnosticReport(any(), any(), any(), anyList());
		assertEquals(1, openmrsTask.getOutput().size());
	}
	
	@Test
	public void aReplacementThatFailsIsReadAgainByTheNextPoll() {
		lisReport("dr-hb", HAEMOGLOBIN);
		Task openmrsTask = openmrsTask();
		recordOn(openmrsTask, loinc(HAEMOGLOBIN), "mrs-hb");
		when(labOnFhirService.holdsResults(eq("mrs-hb"), anyList())).thenReturn(false);
		when(labOnFhirService.replaceResults(eq("mrs-hb"), any(), any(), anyList()))
		        .thenThrow(new APIException("translation failed"));
		
		FetchTaskUpdates.ImportOutcome outcome = poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb"), openmrsTask);
		
		assertTrue(outcome.failed);
		assertFalse(outcome.imported);
	}
	
	@Test
	public void aReportImportedEarlierInTheSamePollIsNotComparedOrReplaced() {
		lisReport("dr-hb", HAEMOGLOBIN);
		lisReport("dr-hb-again", HAEMOGLOBIN);
		when(labOnFhirService.importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), any(), anyList()))
		        .thenReturn(imported("mrs-hb", HAEMOGLOBIN));
		
		poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb", "dr-hb-again"), openmrsTask());
		
		verify(labOnFhirService, never()).holdsResults(any(), anyList());
		verify(labOnFhirService, never()).replaceResults(any(), any(), any(), anyList());
	}
	
	@Test
	public void aReportOpenmrsReadsBackUnderAnotherLoincCodeIsComparedAndNotImportedAgain() {
		lisReport("dr-trop", "42757-5");
		Task openmrsTask = openmrsTask();
		CodeableConcept readBack = new CodeableConcept();
		readBack.addCoding().setCode(LabConcepts.TROPONIN);
		readBack.addCoding().setSystem("http://loinc.org").setCode("10839-9");
		recordOn(openmrsTask, readBack, "mrs-trop");
		when(labOnFhirService.holdsResults(eq("mrs-trop"), anyList())).thenReturn(true);
		
		FetchTaskUpdates.ImportOutcome outcome = poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-trop"), openmrsTask);
		
		assertFalse(outcome.imported);
		assertFalse(outcome.failed);
		verify(labOnFhirService).holdsResults(eq("mrs-trop"), anyList());
		verify(labOnFhirService, never()).importDiagnosticReport(any(), any(), any(), anyList());
		verify(labOnFhirService, never()).replaceResults(any(), any(), any(), anyList());
	}
	
	@Test
	public void twoOutputsNamingARecordedConceptAreComparedOnce() {
		lisReport("dr-hb", HAEMOGLOBIN);
		lisReport("dr-hb-again", HAEMOGLOBIN);
		Task openmrsTask = openmrsTask();
		recordOn(openmrsTask, loinc(HAEMOGLOBIN), "mrs-hb");
		when(labOnFhirService.holdsResults(eq("mrs-hb"), anyList())).thenReturn(false);
		
		poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb", "dr-hb-again"), openmrsTask);
		
		verify(labOnFhirService, times(1)).holdsResults(any(), anyList());
		verify(labOnFhirService, times(1)).replaceResults(any(), any(), any(), anyList());
		verify(labOnFhirService, never()).importDiagnosticReport(any(), any(), any(), anyList());
	}
	
	@Test
	public void aRecordedReportOpenmrsNoLongerHoldsIsLeftAloneWithoutFailingThePoll() {
		lisReport("dr-hb", HAEMOGLOBIN);
		Task openmrsTask = openmrsTask();
		openmrsTask.addOutput().setType(loinc(HAEMOGLOBIN)).setValue(new Reference("mrs-hb"));
		when(diagnosticReportService.get("mrs-hb")).thenThrow(new ResourceGoneException("voided"));
		
		FetchTaskUpdates.ImportOutcome outcome = poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb"), openmrsTask);
		
		assertFalse(outcome.imported);
		assertFalse(outcome.failed);
		verify(labOnFhirService, never()).holdsResults(any(), anyList());
		verify(labOnFhirService, never()).replaceResults(any(), any(), any(), anyList());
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
		
		assertFalse(poll.updateTasksInBundle(Collections.singletonList(completedLisTask(hoursAgo(1), "dr-hb", "dr-hct"))));
	}
	
	@Test
	public void aTaskTheLisLastChangedOverADayAgoNoLongerHoldsTheWindow() {
		lisReport("dr-hb", HAEMOGLOBIN);
		when(taskService.get(OPENMRS_TASK_UUID)).thenReturn(openmrsTask());
		when(labOnFhirService.importDiagnosticReport(any(), any(), any(), anyList()))
		        .thenThrow(new APIException("translation failed"));
		
		assertTrue(poll.updateTasksInBundle(Collections.singletonList(completedLisTask(hoursAgo(25), "dr-hb"))));
	}
	
	@Test
	public void aFailingTaskWithNoLastUpdatedStillHoldsTheWindow() {
		lisReport("dr-hb", HAEMOGLOBIN);
		when(taskService.get(OPENMRS_TASK_UUID)).thenReturn(openmrsTask());
		when(labOnFhirService.importDiagnosticReport(any(), any(), any(), anyList()))
		        .thenThrow(new APIException("translation failed"));
		
		assertFalse(poll.updateTasksInBundle(Collections.singletonList(completedLisTask(null, "dr-hb"))));
	}
	
	@Test
	public void anImportedReportMovesThePollWindowAndTheImportAloneWritesTheCompletedTask() {
		lisReport("dr-hb", HAEMOGLOBIN);
		when(taskService.get(OPENMRS_TASK_UUID)).thenReturn(openmrsTask());
		when(labOnFhirService.importDiagnosticReport(any(), any(), any(), anyList()))
		        .thenReturn(imported("mrs-hb", HAEMOGLOBIN));
		
		assertTrue(poll.updateTasksInBundle(Collections.singletonList(completedLisTask(hoursAgo(1), "dr-hb"))));
		verify(labOnFhirService).importDiagnosticReport(eq(OPENMRS_TASK_UUID),
		    argThat(task -> task.getStatus() == Task.TaskStatus.COMPLETED), any(), anyList());
		verify(taskService, never()).update(any(), any());
	}
	
	@Test
	public void aLoincCodingAfterAnotherCodingIsImported() {
		Bundle bundle = lisReport("dr-hb", HAEMOGLOBIN);
		DiagnosticReport report = (DiagnosticReport) bundle.getEntryFirstRep().getResource();
		CodeableConcept snomedFirst = new CodeableConcept();
		snomedFirst.addCoding().setSystem("http://snomed.info/sct").setCode("441689006");
		snomedFirst.addCoding().setSystem("http://loinc.org").setCode(HAEMOGLOBIN);
		report.setCode(snomedFirst);
		Task openmrsTask = openmrsTask();
		openmrsTask.addOutput().setType(loinc(HAEMATOCRIT)).setValue(new Reference("mrs-hct"));
		when(labOnFhirService.importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), any(), anyList()))
		        .thenReturn(imported("mrs-hb", HAEMOGLOBIN));
		
		FetchTaskUpdates.ImportOutcome outcome = poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb"), openmrsTask);
		
		assertTrue(outcome.imported);
		verify(labOnFhirService).importDiagnosticReport(eq(OPENMRS_TASK_UUID), any(), argThat(isReport("dr-hb")), anyList());
	}
	
	@Test
	public void aReportWithNoLoincCodingIsNotImported() {
		Bundle bundle = lisReport("dr-hb", HAEMOGLOBIN);
		CodeableConcept snomedOnly = new CodeableConcept();
		snomedOnly.addCoding().setSystem("http://snomed.info/sct").setCode("441689006");
		((DiagnosticReport) bundle.getEntryFirstRep().getResource()).setCode(snomedOnly);
		
		FetchTaskUpdates.ImportOutcome outcome = poll.updateOutput(OPENMRS_TASK_UUID, outputs("dr-hb"), openmrsTask());
		
		assertFalse(outcome.imported);
		assertFalse(outcome.failed);
		verify(labOnFhirService, never()).importDiagnosticReport(any(), any(), any(), anyList());
	}
	
	@Test
	public void eachAcceptedTaskGetsItsOwnOrderComment() {
		Order order = new Order();
		when(orderService.getOrderByUuid(ORDER_UUID)).thenReturn(order);
		Task first = openmrsTask();
		first.addBasedOn(new Reference("ServiceRequest/" + ORDER_UUID));
		Task second = openmrsTask();
		second.addBasedOn(new Reference("ServiceRequest/" + ORDER_UUID));
		when(taskService.get(OPENMRS_TASK_UUID)).thenReturn(first, second);
		
		poll.updateTasksInBundle(Arrays.asList(acceptedLisTask(), acceptedLisTask()));
		
		verify(orderService, times(2)).updateOrderFulfillerStatus(order, Order.FulfillerStatus.IN_PROGRESS,
		    "Update Order with remote fhir status : ACCEPTED", "");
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
	
	/** Records an imported report on the OpenMRS Task, as a report OpenMRS still holds. */
	private void recordOn(Task openmrsTask, CodeableConcept type, String openmrsReportUuid) {
		openmrsTask.addOutput().setType(type).setValue(new Reference(openmrsReportUuid));
		when(diagnosticReportService.get(openmrsReportUuid)).thenReturn(new DiagnosticReport());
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
	
	private static Bundle completedLisTask(Date lastUpdated, String... reportIds) {
		Task lisTask = new Task();
		lisTask.setId("lis-task");
		lisTask.addIdentifier().setValue(OPENMRS_TASK_UUID);
		lisTask.setStatus(Task.TaskStatus.COMPLETED);
		lisTask.setOutput(outputs(reportIds));
		if (lastUpdated != null) {
			lisTask.getMeta().setLastUpdated(lastUpdated);
		}
		Bundle bundle = new Bundle();
		bundle.addEntry().setResource(lisTask);
		return bundle;
	}
	
	private static Bundle acceptedLisTask() {
		Task lisTask = new Task();
		lisTask.setId("lis-task");
		lisTask.addIdentifier().setValue(OPENMRS_TASK_UUID);
		lisTask.setStatus(Task.TaskStatus.ACCEPTED);
		Bundle bundle = new Bundle();
		bundle.addEntry().setResource(lisTask);
		return bundle;
	}
	
	private static Date hoursAgo(int hours) {
		return new Date(NOW.getTime() - hours * HOUR);
	}
	
	private static org.mockito.ArgumentMatcher<DiagnosticReport> isReport(String id) {
		return report -> report != null && id.equals(report.getIdElement().getIdPart());
	}
}
