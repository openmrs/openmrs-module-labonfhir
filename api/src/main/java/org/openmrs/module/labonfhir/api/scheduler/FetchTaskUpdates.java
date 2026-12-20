package org.openmrs.module.labonfhir.api.scheduler;

import static org.apache.commons.lang3.exception.ExceptionUtils.getStackTrace;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import ca.uhn.fhir.rest.param.DateRangeParam;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import lombok.AccessLevel;
import lombok.Setter;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.hibernate.SessionFactory;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.ResourceType;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.Task;
import org.hl7.fhir.r4.model.codesystems.TaskStatus;
import org.openmrs.Concept;
import org.openmrs.Order;
import org.openmrs.Order.FulfillerStatus;
import org.openmrs.api.OrderService;
import org.openmrs.module.fhir2.FhirConstants;
import org.openmrs.module.fhir2.api.FhirDiagnosticReportService;
import org.openmrs.module.fhir2.api.FhirPractitionerService;
import org.openmrs.module.fhir2.api.FhirTaskService;
import org.openmrs.module.fhir2.api.dao.FhirObservationDao;
import org.openmrs.module.fhir2.api.translators.ConceptTranslator;
import org.openmrs.module.fhir2.api.translators.ObservationReferenceTranslator;
import org.openmrs.module.labonfhir.FhirConfig;
import org.openmrs.module.labonfhir.LabOnFhirConfig;
import org.openmrs.module.labonfhir.api.model.TaskRequest;
import org.openmrs.module.labonfhir.api.service.LabOnFhirService;
import org.openmrs.module.labonfhir.api.service.impl.LabOnFhirServiceImpl;
import org.openmrs.scheduler.tasks.AbstractTask;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

@Component
@Setter(AccessLevel.PACKAGE)
public class FetchTaskUpdates extends AbstractTask implements ApplicationContextAware {
	
	private static Log log = LogFactory.getLog(FetchTaskUpdates.class);
	
	private static ApplicationContext applicationContext;
	
	private static String LOINC_SYSTEM = "http://loinc.org";
	
	private static final String STATUS_COMMENT = "Update Order with remote fhir status : ";
	
	/**
	 * How long after the LIS last changed a Task the poll keeps reading it again for a failed import.
	 */
	static final long RETRY_HOURS = 24;
	
	@Autowired
	private LabOnFhirConfig config;
	
	@Autowired
	@Qualifier("labOrderFhirConfig")
	private FhirConfig fhirConfig;
	
	@Autowired
	@Qualifier("fhirR4")
	private FhirContext fhirContext;
	
	@Autowired
	private FhirTaskService taskService;
	
	@Autowired
	FhirObservationDao observationDao;
	
	@Autowired
	OrderService orderService;
	
	@Autowired
	ObservationReferenceTranslator observationReferenceTranslator;
	
	@Autowired
	ConceptTranslator conceptTranslator;
	
	@Autowired
	FhirDiagnosticReportService diagnosticReportService;
	
	@Autowired
	@Qualifier("sessionFactory")
	SessionFactory sessionFactory;
	
	@Autowired
	private LabOnFhirService labOnFhirService;
	
	@Autowired
	private FhirPractitionerService practitionerService;
	
	@Override
	public void execute() {
		
		try {
			applicationContext.getAutowireCapableBeanFactory().autowireBean(this);
		}
		catch (Exception e) {
			// return;
		}
		
		if (!config.isLisEnabled()) {
			return;
		}
		
		try {
			DateTimeFormatter dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");
			Date newDate = new Date();
			ZoneId zone = ZoneId.systemDefault();
			ZonedDateTime newZoneDate = newDate.toInstant().atZone(zone);
			
			Calendar calendar = Calendar.getInstance();
			calendar.setTime(newDate);
			calendar.add(Calendar.YEAR, -5);
			Date fiveYearsAgo = calendar.getTime();
			
			TaskRequest lastRequest = labOnFhirService.getLastTaskRequest();
			String lastRequestDate = dateFormat.format(fiveYearsAgo.toInstant().atZone(zone));
			if (lastRequest != null) {
				lastRequestDate = dateFormat.format(lastRequest.getRequestDate().toInstant().atZone(zone));
			}
			
			String practitionerId = config.getLisUserUuid();
			
			String currentTime = dateFormat.format(newZoneDate);
			DateRangeParam lastUpdated = new DateRangeParam().setLowerBound(lastRequestDate).setUpperBound(currentTime);
			
			// Get List of Tasks that belong to this instance and update them
			Bundle taskBundle = new Bundle();
			Boolean userExists = true;
			try {
				practitionerService.get(config.getLisUserUuid());
				userExists = true;
			}
			catch (Exception e) {
				userExists = false;
			}
			if (userExists) {
				taskBundle = fhirConfig.getFhirClient().search().forResource(Task.class)
				        .where(Task.IDENTIFIER.hasSystemWithAnyCode(FhirConstants.OPENMRS_FHIR_EXT_TASK_IDENTIFIER))
				        .where(Task.OWNER.hasId(practitionerId))
				        .where(Task.STATUS.exactly().codes(TaskStatus.COMPLETED.toCode(), TaskStatus.ACCEPTED.toCode(),
				            TaskStatus.REJECTED.toCode(), TaskStatus.CANCELLED.toCode()))
				        .lastUpdated(lastUpdated).returnBundle(Bundle.class).execute();
			} else {
				taskBundle = fhirConfig.getFhirClient().search().forResource(Task.class)
				        .where(Task.IDENTIFIER.hasSystemWithAnyCode(FhirConstants.OPENMRS_FHIR_EXT_TASK_IDENTIFIER))
				        .where(Task.STATUS.exactly().codes(TaskStatus.COMPLETED.toCode(), TaskStatus.ACCEPTED.toCode(),
				            TaskStatus.REJECTED.toCode(), TaskStatus.CANCELLED.toCode()))
				        .lastUpdated(lastUpdated).returnBundle(Bundle.class).execute();
				
			}
			
			log.debug(fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(taskBundle));
			List<Bundle> taskBundles = new ArrayList<>();
			taskBundles.add(taskBundle);
			//Support FHIR Server Pagination
			while (taskBundle.getLink(IBaseBundle.LINK_NEXT) != null) {
				taskBundle = fhirConfig.getFhirClient().loadPage().next(taskBundle).execute();
				taskBundles.add(taskBundle);
			}
			if (updateTasksInBundle(taskBundles)) {
				TaskRequest request = new TaskRequest();
				request.setRequestDate(newDate);
				labOnFhirService.saveOrUpdateTaskRequest(request);
			}
		}
		catch (Exception e) {
			log.error("ERROR executing FetchTaskUpdates : " + e.toString() + getStackTrace(e));
		}
		
		super.startExecuting();
	}
	
	@Override
	public void shutdown() {
		log.debug("shutting down FetchTaskUpdates Task");
		
		this.stopExecuting();
	}
	
	/**
	 * Applies the LIS Tasks to their OpenMRS Tasks.
	 *
	 * @return whether the next poll may start after this one: something was updated or given up, and no
	 *         result import failed for a Task the LIS changed in the last {@link #RETRY_HOURS} hours.
	 *         Such a failure keeps the window, so the next poll reads that Task again and imports what
	 *         is missing; reports already recorded on a Task are skipped. A Task the LIS last changed
	 *         earlier is given up and logged, and comes back when the LIS changes it.
	 */
	Boolean updateTasksInBundle(List<Bundle> taskBundles) {
		Boolean tasksUpdated = false;
		boolean importFailed = false;
		boolean gaveUp = false;
		for (Bundle bundle : taskBundles) {
			for (Iterator tasks = bundle.getEntry().iterator(); tasks.hasNext();) {
				String openmrsTaskUuid = null;
				
				try {
					// Read incoming LIS Task
					Task openelisTask = (Task) ((Bundle.BundleEntryComponent) tasks.next()).getResource();
					openmrsTaskUuid = openelisTask.getIdentifierFirstRep().getValue();
					// Find original openmrs task using Identifier
					Task openmrsTask = taskService.get(openmrsTaskUuid);
					
					// Only update if matching OpenMRS Task found
					if (openmrsTask != null) {
						// Handle status
						if (openelisTask.getStatus().toString().equals(TaskStatus.COMPLETED.toString())) {
							
							openmrsTask.setStatus(openelisTask.getStatus());
							
							if (openmrsTask.hasBasedOn()) {
								setOrderNumberFromLIS(openmrsTask.getBasedOn());
							}
							ImportOutcome outcome = openelisTask.hasOutput()
							        ? updateOutput(openmrsTaskUuid, openelisTask.getOutput(), openmrsTask)
							        : new ImportOutcome();
							if (outcome.imported) {
								tasksUpdated = true;
							}
							if (outcome.failed && stillRetried(openelisTask)) {
								importFailed = true;
							} else if (outcome.failed) {
								gaveUp = true;
								log.error("Task " + openmrsTaskUuid
								        + " still has reports that could not be imported, and the LIS "
								        + "last changed it more than " + RETRY_HOURS
								        + " hours ago, so the poll stops reading " + "it again until the LIS changes it");
							}
						}
						
						if (openelisTask.getStatus().toString().equals(TaskStatus.REJECTED.toString())) {
							openmrsTask.setStatus(openelisTask.getStatus());
							setOrderStatus(openmrsTask.getBasedOn(), openelisTask.getStatus().toCode(),
							    Order.FulfillerStatus.EXCEPTION, STATUS_COMMENT + openelisTask.getStatus().toString());
							tasksUpdated = true;
						}
						
						if (openelisTask.getStatus().toString().equals(TaskStatus.CANCELLED.toString())) {
							openmrsTask.setStatus(openelisTask.getStatus());
							setOrderStatus(openmrsTask.getBasedOn(), openelisTask.getStatus().toCode(),
							    Order.FulfillerStatus.EXCEPTION, STATUS_COMMENT + openelisTask.getStatus().toString());
							tasksUpdated = true;
						}
						
						if (openelisTask.getStatus().toString().equals(TaskStatus.ACCEPTED.toString())) {
							openmrsTask.setStatus(openelisTask.getStatus());
							setOrderStatus(openmrsTask.getBasedOn(), openelisTask.getStatus().toCode(),
							    Order.FulfillerStatus.IN_PROGRESS, STATUS_COMMENT + openelisTask.getStatus().toString());
							tasksUpdated = true;
						}
					}
				}
				catch (Exception e) {
					log.error("Could not save task " + openmrsTaskUuid + ":" + e.toString() + getStackTrace(e));
				}
			}
		}
		return (tasksUpdated || gaveUp) && !importFailed;
	}
	
	/**
	 * Whether a Task with a failed import is read again by the next poll: the LIS changed it in the
	 * last {@link #RETRY_HOURS} hours, or it carries no last change time.
	 */
	private boolean stillRetried(Task openelisTask) {
		Date lastUpdated = openelisTask.getMeta().getLastUpdated();
		return lastUpdated == null || now().getTime() - lastUpdated.getTime() < RETRY_HOURS * 60L * 60L * 1000L;
	}
	
	private void setOrderNumberFromLIS(List<Reference> basedOn) {
		basedOn.forEach(ref -> {
			if (ref.hasReferenceElement()) {
				IIdType referenceElement = ref.getReferenceElement();
				if ("ServiceRequest".equals(referenceElement.getResourceType())) {
					String serviceRequestUuid = referenceElement.getIdPart();
					try {
						ServiceRequest serviceRequest = fhirConfig.getFhirClient().read().resource(ServiceRequest.class)
						        .withId(serviceRequestUuid).execute();
						if (serviceRequest.hasRequisition()) {
							Order order = orderService.getOrderByUuid(serviceRequestUuid);
							if (order != null) {
								String commentText = "Update Order with Accesion Number From LIS";
								String accessionNumber = serviceRequest.getRequisition().getValue();
								orderService.updateOrderFulfillerStatus(order, Order.FulfillerStatus.COMPLETED, commentText,
								    accessionNumber);
							}
						}
					}
					catch (ResourceNotFoundException e) {
						log.error(
						    "Could not Fetch ServiceRequest/" + serviceRequestUuid + ":" + e.toString() + getStackTrace(e));
					}
					catch (Exception e) {
						log.error("Could not record the LIS accession number on order " + serviceRequestUuid + ": "
						        + e.toString() + getStackTrace(e));
					}
				}
			}
		});
	}
	
	/**
	 * Imports each DiagnosticReport the LIS Task names that carries a LOINC coding, in any position,
	 * and whose concept the OpenMRS Task does not already record, each on its own: one that fails is
	 * logged and leaves nothing behind, and the others still import. A report of a concept the Task
	 * records is compared with the OpenMRS report recorded for it, and its results are replaced when
	 * the LIS changed them. A concept imported or compared earlier in the same list is left alone. Each
	 * report left out is logged with the reason. Reports are matched by OpenMRS concept, not by LOINC
	 * code: fhir2 reads a concept back with one code per system, which need not be the one the LIS
	 * sent.
	 */
	ImportOutcome updateOutput(String openmrsTaskUuid, List<Task.TaskOutputComponent> output, Task openmrsTask) {
		Map<String, String> recordedReports = recordedReportsOf(openmrsTask);
		Set<String> handledConcepts = new HashSet<>(recordedReports.keySet());
		ImportOutcome outcome = new ImportOutcome();
		for (Task.TaskOutputComponent outputRef : output) {
			String openelisDiagnosticReportUuid = ((Reference) outputRef.getValue()).getReferenceElement().getIdPart();
			try {
				Bundle diagnosticReportBundle = fetchDiagnosticReport(openelisDiagnosticReportUuid);
				DiagnosticReport diagnosticReport = (DiagnosticReport) diagnosticReportBundle.getEntryFirstRep()
				        .getResource();
				String loincCode = loincCodeOf(diagnosticReport);
				if (loincCode == null) {
					log.warn("DiagnosticReport/" + openelisDiagnosticReportUuid + " for Task " + openmrsTaskUuid
					        + " has no LOINC coding, so it is not imported");
					continue;
				}
				String concept = conceptKeyOf(diagnosticReport.getCode(), loincCode);
				String recordedReport = recordedReports.remove(concept);
				if (recordedReport != null) {
					List<Observation> results = observationsOf(diagnosticReportBundle);
					if (!stillHeld(recordedReport)) {
						log.warn("DiagnosticReport/" + openelisDiagnosticReportUuid + " for Task " + openmrsTaskUuid
						        + " was imported as DiagnosticReport/" + recordedReport
						        + ", which OpenMRS no longer holds (voided or deleted), so a change to it is not applied");
					} else if (labOnFhirService.holdsResults(recordedReport, results)) {
						log.debug("DiagnosticReport/" + openelisDiagnosticReportUuid + " for Task " + openmrsTaskUuid
						        + " has LOINC " + loincCode + ", already imported with these results");
					} else {
						labOnFhirService.replaceResults(recordedReport, openmrsTask, diagnosticReport, results);
						outcome.imported = true;
						log.info("DiagnosticReport/" + openelisDiagnosticReportUuid + " for Task " + openmrsTaskUuid
						        + " has results the LIS changed after the import, so they replaced the results of "
						        + "DiagnosticReport/" + recordedReport);
					}
					continue;
				}
				if (handledConcepts.contains(concept)) {
					log.warn("DiagnosticReport/" + openelisDiagnosticReportUuid + " for Task " + openmrsTaskUuid
					        + " has LOINC " + loincCode + ", whose concept this Task already imported, so it is not "
					        + "imported again");
					continue;
				}
				DiagnosticReport imported = labOnFhirService.importDiagnosticReport(openmrsTaskUuid, openmrsTask,
				    diagnosticReport, observationsOf(diagnosticReportBundle));
				openmrsTask.addOutput(LabOnFhirServiceImpl.outputFor(imported));
				handledConcepts.add(concept);
				outcome.imported = true;
			}
			catch (Exception e) {
				outcome.failed = true;
				log.error(
				    "Could not import DiagnosticReport/" + openelisDiagnosticReportUuid + " for Task " + openmrsTaskUuid
				            + "; nothing of it was kept and the next poll tries again: " + e.toString() + getStackTrace(e));
			}
		}
		return outcome;
	}
	
	/**
	 * Whether OpenMRS still holds the DiagnosticReport a Task records. One voided or deleted in OpenMRS
	 * is left alone rather than failing every poll.
	 */
	boolean stillHeld(String openmrsReportUuid) {
		try {
			return diagnosticReportService.get(openmrsReportUuid) != null;
		}
		catch (ResourceNotFoundException | ResourceGoneException e) {
			return false;
		}
	}
	
	/**
	 * The key a report or Task output is matched by: the uuid of the OpenMRS concept its code stands
	 * for, or its LOINC code when it stands for none.
	 */
	String conceptKeyOf(CodeableConcept code, String loincCode) {
		Concept concept = conceptTranslator.toOpenmrsType(code);
		return concept != null ? concept.getUuid() : LOINC_SYSTEM + "|" + loincCode;
	}
	
	/** The time the poll runs at. */
	Date now() {
		return new Date();
	}
	
	/** The LIS DiagnosticReport with its Observations and subject. */
	Bundle fetchDiagnosticReport(String openelisDiagnosticReportUuid) throws Exception {
		return fhirConfig.getFhirClient().search().forResource(DiagnosticReport.class)
		        .where(new TokenClientParam("_id").exactly().code(openelisDiagnosticReportUuid))
		        .include(DiagnosticReport.INCLUDE_RESULT).include(DiagnosticReport.INCLUDE_SUBJECT)
		        .returnBundle(Bundle.class).execute();
	}
	
	private static List<Observation> observationsOf(Bundle diagnosticReportBundle) {
		List<Observation> observations = new ArrayList<>();
		for (Bundle.BundleEntryComponent entry : diagnosticReportBundle.getEntry()) {
			if (entry.hasResource() && ResourceType.Observation.equals(entry.getResource().getResourceType())) {
				observations.add((Observation) entry.getResource());
			}
		}
		return observations;
	}
	
	private static String loincCodeOf(DiagnosticReport diagnosticReport) {
		for (Coding coding : diagnosticReport.getCode().getCoding()) {
			if (LOINC_SYSTEM.equals(coding.getSystem()) && coding.hasCode()) {
				return coding.getCode();
			}
		}
		return null;
	}
	
	/**
	 * The OpenMRS DiagnosticReport the Task records for each concept it imported, keyed like
	 * {@link #conceptKeyOf}, so a report the LIS changed after the import is compared with it once per
	 * poll.
	 */
	private Map<String, String> recordedReportsOf(Task openmrsTask) {
		Map<String, String> reports = new HashMap<>();
		openmrsTask.getOutput().forEach(out -> {
			if (out.getValue() instanceof Reference && ((Reference) out.getValue()).hasReference()) {
				String report = ((Reference) out.getValue()).getReferenceElement().getIdPart();
				Concept concept = conceptTranslator.toOpenmrsType(out.getType());
				if (concept != null) {
					reports.putIfAbsent(concept.getUuid(), report);
				} else {
					out.getType().getCoding().stream().filter(coding -> LOINC_SYSTEM.equals(coding.getSystem()))
					        .forEach(coding -> reports.putIfAbsent(LOINC_SYSTEM + "|" + coding.getCode(), report));
				}
			}
		});
		return reports;
	}
	
	/** What the import of one Task's reports did. */
	static class ImportOutcome {
		
		boolean imported;
		
		boolean failed;
	}
	
	private void setOrderStatus(List<Reference> basedOn, String string, FulfillerStatus fulfillerStatus,
	        String commentText) {
		basedOn.forEach(ref -> {
			if (ref.hasReferenceElement()) {
				IIdType referenceElement = ref.getReferenceElement();
				if ("ServiceRequest".equals(referenceElement.getResourceType())) {
					String serviceRequestUuid = referenceElement.getIdPart();
					try {
						
						Order order = orderService.getOrderByUuid(serviceRequestUuid);
						if (order != null) {
							String accessionNumber = "";
							orderService.updateOrderFulfillerStatus(order, fulfillerStatus, commentText, accessionNumber);
						}
						
					}
					catch (ResourceNotFoundException e) {
						log.error(
						    "Could not Fetch ServiceRequest/" + serviceRequestUuid + ":" + e.toString() + getStackTrace(e));
					}
				}
			}
		});
	}
	
	@Override
	public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
		this.applicationContext = applicationContext;
	}
}
