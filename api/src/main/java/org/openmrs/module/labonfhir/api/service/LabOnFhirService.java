package org.openmrs.module.labonfhir.api.service;

import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Task;
import org.openmrs.api.OpenmrsService;
import org.openmrs.module.labonfhir.api.model.FailedTask;
import org.openmrs.module.labonfhir.api.model.TaskRequest;

import java.util.List;
import org.openmrs.api.APIException;
import org.springframework.transaction.annotation.Transactional;

public interface LabOnFhirService extends OpenmrsService {
	
	/**
	 * Returns FailedTask by uuid
	 * 
	 * @param uuid
	 * @return FailedTask
	 * @throws APIException
	 */
	//@Authorized()
	@Transactional(readOnly = true)
	FailedTask getFailedTaskByUuid(String uuid) throws APIException;
	
	/**
	 * Saves an FailedTask
	 * 
	 * @param failedTask
	 * @return FailedTask
	 * @throws APIException
	 */
	@Transactional
	FailedTask saveOrUpdateFailedTask(FailedTask failedTask) throws APIException;
	
	/**
	 * Returns Unsent or Sent FailedTask . if the isSent param equals null , it returns all Failed Tasks
	 * 
	 * @param isSent
	 * @return List of FailedTasks
	 * @throws APIException
	 */
	@Transactional
	List<FailedTask> getAllFailedTasks(Boolean isSent) throws APIException;
	
	/**
	 * Saves an TaskRequest
	 * 
	 * @param taskRequest
	 * @return TaskRequest
	 * @throws APIException
	 */
	@Transactional
	TaskRequest saveOrUpdateTaskRequest(TaskRequest taskRequest) throws APIException;
	
	/**
	 * Returns the Last Task Request
	 * 
	 * @throws APIException
	 */
	@Transactional(readOnly = true)
	TaskRequest getLastTaskRequest() throws APIException;
	
	/**
	 * Imports one DiagnosticReport the LIS returned, with its Observations, and records it as an output
	 * of the OpenMRS Task, in one transaction. If any part fails nothing is kept, so a later poll can
	 * import the report again without leaving copies of its results.
	 *
	 * @param openmrsTaskUuid the OpenMRS Task the report answers
	 * @param openmrsTask that Task as read for this poll; it is not changed
	 * @param diagnosticReport the LIS report
	 * @param observations the report's results, as the LIS returned them
	 * @return the DiagnosticReport created in OpenMRS
	 * @throws APIException
	 */
	@Transactional
	DiagnosticReport importDiagnosticReport(String openmrsTaskUuid, Task openmrsTask, DiagnosticReport diagnosticReport,
	        List<Observation> observations) throws APIException;
	
}
