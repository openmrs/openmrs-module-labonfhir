package org.openmrs.module.labonfhir.api.service.impl;

import java.util.ArrayList;
import java.util.List;

import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.ResourceType;
import org.hl7.fhir.r4.model.Task;
import org.openmrs.api.APIException;
import org.openmrs.module.fhir2.FhirConstants;
import org.openmrs.module.fhir2.api.FhirDiagnosticReportService;
import org.openmrs.module.fhir2.api.FhirObservationService;
import org.openmrs.module.fhir2.api.FhirTaskService;
import org.openmrs.module.labonfhir.api.dao.LabOnFhirDao;
import org.openmrs.module.labonfhir.api.model.FailedTask;
import org.openmrs.module.labonfhir.api.model.TaskRequest;
import org.openmrs.module.labonfhir.api.service.LabOnFhirService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component("labOnFhirService")
public class LabOnFhirServiceImpl implements LabOnFhirService {
	
	@Autowired
	LabOnFhirDao dao;
	
	@Autowired
	FhirObservationService observationService;
	
	@Autowired
	FhirDiagnosticReportService diagnosticReportService;
	
	@Autowired
	FhirTaskService taskService;
	
	/**
	 * Injected in moduleApplicationContext.xml
	 */
	public void setDao(LabOnFhirDao dao) {
		this.dao = dao;
	}
	
	@Override
	public FailedTask getFailedTaskByUuid(String uuid) throws APIException {
		return dao.getFailedTaskByUuid(uuid);
	}
	
	@Override
	public FailedTask saveOrUpdateFailedTask(FailedTask failedTask) throws APIException {
		return dao.saveOrUpdateFailedTask(failedTask);
	}
	
	@Override
	public List<FailedTask> getAllFailedTasks(Boolean isSent) throws APIException {
		return dao.getAllFailedTasks(isSent);
	}
	
	@Override
	public void onStartup() {
		
	}
	
	@Override
	public void onShutdown() {
		
	}
	
	@Override
	public TaskRequest getLastTaskRequest() throws APIException {
		return dao.getLastTaskRequest();
	}
	
	@Override
	public TaskRequest saveOrUpdateTaskRequest(TaskRequest taskRequest) throws APIException {
		return dao.saveOrUpdateTaskRequest(taskRequest);
	}
	
	/**
	 * Imports the report under a uuid OpenMRS assigns: the LIS id is dropped. The report and its
	 * results are based on the OpenMRS order the Task answers, not on the LIS's own ServiceRequest,
	 * which OpenMRS does not hold and which fhir2 4.x rejects. The Task output written in the same
	 * transaction is what marks the report as imported for later polls.
	 */
	@Override
	public DiagnosticReport importDiagnosticReport(String openmrsTaskUuid, Task openmrsTask,
	        DiagnosticReport diagnosticReport, List<Observation> observations) throws APIException {
		List<Reference> results = new ArrayList<>();
		for (Observation observation : observations) {
			observation.setEncounter(openmrsTask.getEncounter());
			observation.setBasedOn(openmrsTask.getBasedOn());
			Observation created = observationService.create(observation);
			results.add(new Reference().setReference(ResourceType.Observation + "/" + created.getIdElement().getIdPart()));
		}
		diagnosticReport.setId((String) null);
		diagnosticReport.setBasedOn(openmrsTask.getBasedOn());
		diagnosticReport.setResult(results);
		diagnosticReport.setEncounter(openmrsTask.getEncounter());
		DiagnosticReport imported = diagnosticReportService.create(diagnosticReport);
		
		Task answered = openmrsTask.copy();
		answered.addOutput(outputFor(imported));
		taskService.update(openmrsTaskUuid, answered);
		return imported;
	}
	
	/**
	 * The Task output that names an imported DiagnosticReport, as the poll reads it back to skip a
	 * report already imported.
	 */
	public static Task.TaskOutputComponent outputFor(DiagnosticReport imported) {
		Task.TaskOutputComponent output = new Task.TaskOutputComponent();
		output.setValue(
		    new Reference().setType(FhirConstants.DIAGNOSTIC_REPORT).setReference(imported.getIdElement().getIdPart()));
		output.setType(imported.getCode());
		return output;
	}
	
}
