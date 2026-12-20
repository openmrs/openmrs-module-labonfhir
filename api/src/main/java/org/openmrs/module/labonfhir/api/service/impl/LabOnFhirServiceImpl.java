package org.openmrs.module.labonfhir.api.service.impl;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.ResourceType;
import org.hl7.fhir.r4.model.Task;
import org.hl7.fhir.r4.model.Type;
import org.openmrs.Concept;
import org.openmrs.api.APIException;
import org.openmrs.module.fhir2.FhirConstants;
import org.openmrs.module.fhir2.api.FhirDiagnosticReportService;
import org.openmrs.module.fhir2.api.FhirObservationService;
import org.openmrs.module.fhir2.api.FhirTaskService;
import org.openmrs.module.fhir2.api.translators.ConceptTranslator;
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
	
	@Autowired
	ConceptTranslator conceptTranslator;
	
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
	
	@Override
	public boolean holdsResults(String openmrsReportUuid, List<Observation> observations) throws APIException {
		List<Observation> held = new ArrayList<>();
		for (Reference result : diagnosticReportService.get(openmrsReportUuid).getResult()) {
			held.add(observationService.get(result.getReferenceElement().getIdPart()));
		}
		if (held.size() != observations.size()) {
			return false;
		}
		for (Observation observation : observations) {
			if (held.stream().noneMatch(openmrsResult -> sameConcept(observation.getCode(), openmrsResult.getCode())
			        && sameValue(observation.getValue(), openmrsResult.getValue()))) {
				return false;
			}
		}
		return true;
	}
	
	@Override
	public DiagnosticReport replaceResults(String openmrsReportUuid, Task openmrsTask, DiagnosticReport diagnosticReport,
	        List<Observation> observations) throws APIException {
		DiagnosticReport openmrsReport = diagnosticReportService.get(openmrsReportUuid);
		List<Reference> results = new ArrayList<>();
		for (Observation observation : observations) {
			observation.setEncounter(openmrsTask.getEncounter());
			observation.setBasedOn(openmrsTask.getBasedOn());
			Observation created = observationService.create(observation);
			results.add(new Reference().setReference(ResourceType.Observation + "/" + created.getIdElement().getIdPart()));
		}
		for (Reference replaced : openmrsReport.getResult()) {
			observationService.delete(replaced.getReferenceElement().getIdPart());
		}
		openmrsReport.setResult(results);
		if (diagnosticReport.hasStatus()) {
			openmrsReport.setStatus(diagnosticReport.getStatus());
		}
		if (diagnosticReport.hasIssued()) {
			openmrsReport.setIssued(diagnosticReport.getIssued());
		}
		return diagnosticReportService.update(openmrsReportUuid, openmrsReport);
	}
	
	/**
	 * Whether two codes stand for the same OpenMRS concept. fhir2 reads a concept back with one code
	 * per system, which need not be the code the LIS sent, so codes are compared through the concept
	 * they map to, and by a shared coding only when either maps to none.
	 */
	boolean sameConcept(CodeableConcept one, CodeableConcept other) {
		Concept concept = conceptTranslator.toOpenmrsType(one);
		Concept otherConcept = conceptTranslator.toOpenmrsType(other);
		if (concept != null && otherConcept != null) {
			return concept.getUuid().equals(otherConcept.getUuid());
		}
		return sharesCoding(one, other);
	}
	
	/**
	 * Whether two concepts share a coding: the same system and code.
	 */
	static boolean sharesCoding(CodeableConcept one, CodeableConcept other) {
		for (Coding coding : one.getCoding()) {
			for (Coding otherCoding : other.getCoding()) {
				if (coding.hasCode() && Objects.equals(coding.getSystem(), otherCoding.getSystem())
				        && coding.getCode().equals(otherCoding.getCode())) {
					return true;
				}
			}
		}
		return false;
	}
	
	/**
	 * Whether two result values are the same result: a number by its value whatever its unit spelling
	 * or scale, a coded value by its concept, a text, date or flag by its value.
	 */
	boolean sameValue(Type one, Type other) {
		if (one == null || other == null) {
			return one == other;
		}
		if (one instanceof Quantity && other instanceof Quantity) {
			BigDecimal value = ((Quantity) one).getValue();
			BigDecimal otherValue = ((Quantity) other).getValue();
			return value == null ? otherValue == null : otherValue != null && value.compareTo(otherValue) == 0;
		}
		if (one instanceof CodeableConcept && other instanceof CodeableConcept) {
			return sameConcept((CodeableConcept) one, (CodeableConcept) other);
		}
		if (one.isPrimitive() && other.isPrimitive()) {
			return Objects.equals(one.primitiveValue(), other.primitiveValue());
		}
		return one.equalsDeep(other);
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
