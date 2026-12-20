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
	
	/**
	 * Whether the OpenMRS DiagnosticReport imported earlier still holds the results the LIS returns
	 * now: as many results, and every LIS result has an OpenMRS result of the report for the same
	 * concept with the same value. Codes are compared by the OpenMRS concept they map to, a number by
	 * its value only, a coded value by its concept.
	 *
	 * @param openmrsReportUuid the OpenMRS DiagnosticReport the Task records for the report's code
	 * @param observations the report's results, as the LIS returns them now
	 * @return true when nothing has to change in OpenMRS
	 * @throws APIException
	 */
	@Transactional(readOnly = true)
	boolean holdsResults(String openmrsReportUuid, List<Observation> observations) throws APIException;
	
	/**
	 * Replaces the results of a DiagnosticReport imported earlier with the ones the LIS returns now,
	 * after the LIS corrected them, in one transaction: the new results are saved first, then the old
	 * ones are voided and the report names the new ones. If any part fails nothing changes. The Task
	 * already records the report and is not changed.
	 *
	 * @param openmrsReportUuid the OpenMRS DiagnosticReport the Task records for the report's code
	 * @param openmrsTask the OpenMRS Task the report answers, for the encounter and order of the
	 *            results
	 * @param diagnosticReport the LIS report
	 * @param observations the report's results, as the LIS returns them now
	 * @return the OpenMRS DiagnosticReport with its new results
	 * @throws APIException
	 */
	@Transactional
	DiagnosticReport replaceResults(String openmrsReportUuid, Task openmrsTask, DiagnosticReport diagnosticReport,
	        List<Observation> observations) throws APIException;
	
}
