package org.openmrs.module.labonfhir.api.scheduler;

import static org.apache.commons.lang3.exception.ExceptionUtils.getStackTrace;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import ca.uhn.fhir.rest.param.DateRangeParam;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import lombok.AccessLevel;
import lombok.Setter;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.hibernate.SessionFactory;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.ResourceType;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.hl7.fhir.r4.model.Task;
import org.hl7.fhir.r4.model.codesystems.TaskStatus;
import org.openmrs.Concept;
import org.openmrs.ConceptMap;
import org.openmrs.ConceptSet;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.api.ConceptService;
import org.openmrs.api.ObsService;
import org.openmrs.api.OrderService;
import org.openmrs.module.fhir2.FhirConstants;
import org.openmrs.module.fhir2.api.FhirDiagnosticReportService;
import org.openmrs.module.fhir2.api.FhirObservationService;
import org.openmrs.module.fhir2.api.FhirPractitionerService;
import org.openmrs.module.fhir2.api.FhirTaskService;
import org.openmrs.module.fhir2.api.dao.FhirObservationDao;
import org.openmrs.module.fhir2.api.translators.ObservationReferenceTranslator;
import org.openmrs.module.labonfhir.FhirConfig;
import org.openmrs.module.labonfhir.LabOnFhirConfig;
import org.openmrs.module.labonfhir.api.model.TaskRequest;
import org.openmrs.module.labonfhir.api.service.LabOnFhirService;
import org.openmrs.module.labonfhir.api.util.FormObsGroupResolver;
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
	private FhirDiagnosticReportService diagnosticReportService;
	
	@Autowired
	FhirObservationDao observationDao;
	
	@Autowired
	FhirObservationService observationService;
	
	@Autowired
	OrderService orderService;
	
	@Autowired
	ConceptService conceptService;
	
	@Autowired
	ObsService obsService;
	
	@Autowired
	ObservationReferenceTranslator observationReferenceTranslator;
	
	@Autowired
	@Qualifier("sessionFactory")
	SessionFactory sessionFactory;
	
	@Autowired
	private LabOnFhirService labOnFhirService;
	
	@Autowired
	private FhirPractitionerService practitionerService;
	
	private FormObsGroupResolver formObsGroupResolver;
	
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
			Boolean tasksUpdated = updateTasksInBundle(taskBundles);
			if (tasksUpdated) {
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
	
	private Boolean updateTasksInBundle(List<Bundle> taskBundles) {
		Boolean tasksUpdated = false;
		String commentText = "Update Order with remote fhir status : ";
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
							
							Boolean taskOutPutUpdated = false;
							if (openelisTask.hasOutput()) {
								// openmrsTask.setOutput(openelisTask.getOutput());
								taskOutPutUpdated = updateOutput(openelisTask.getOutput(), openmrsTask);
							}
							if (taskOutPutUpdated) {
								taskService.update(openmrsTaskUuid, openmrsTask);
								tasksUpdated = taskOutPutUpdated;
							}
						}
						
						if (openelisTask.getStatus().toString().equals(TaskStatus.REJECTED.toString())) {
							openmrsTask.setStatus(openelisTask.getStatus());
							commentText = commentText + TaskStatus.REJECTED.toString();
							tasksUpdated = true;
							log.debug("Lab On FHIR : OpenELIS Task Rejected");
						}
						
						if (openelisTask.getStatus().toString().equals(TaskStatus.CANCELLED.toString())) {
							openmrsTask.setStatus(openelisTask.getStatus());
							commentText = commentText + TaskStatus.CANCELLED.toString();
							tasksUpdated = true;
							log.debug("Lab On FHIR : OpenELIS Task Cancelled");
						}
						
						if (openelisTask.getStatus().toString().equals(TaskStatus.ACCEPTED.toString())) {
							openmrsTask.setStatus(openelisTask.getStatus());
							commentText = commentText + TaskStatus.ACCEPTED.toString();
							tasksUpdated = true;
							log.debug("Lab On FHIR : OpenELIS Task Accepted");
						}
					}
				}
				catch (Exception e) {
					log.error("Could not save task " + openmrsTaskUuid + ":" + e.toString() + getStackTrace(e));
				}
			}
		}
		return tasksUpdated;
	}
	
	private Boolean updateOutput(List<Task.TaskOutputComponent> output, Task openmrsTask) {
		
		Reference encounterReference = openmrsTask.getEncounter();
		List<Reference> basedOn = openmrsTask.getBasedOn();
		List<String> allExistingLoincCodes = new ArrayList<>();
		Boolean taskOutPutUpdated = false;
		// openmrsTask.getOutput().stream().map(ouput -> ouput.getType().getCoding());
		openmrsTask.getOutput().forEach(out -> {
			out.getType().getCoding().stream().filter(coding -> coding.hasSystem())
			        .filter(coding -> coding.getSystem().equals(LOINC_SYSTEM)).forEach(coding -> {
				        allExistingLoincCodes.add(coding.getCode());
			        });
		});
		if (!output.isEmpty()) {
			try {
				// Save each output entry
				for (Iterator outputRefI = output.stream().iterator(); outputRefI.hasNext();) {
					Task.TaskOutputComponent outputRef = (Task.TaskOutputComponent) outputRefI.next();
					String openelisDiagnosticReportUuid = ((Reference) outputRef.getValue()).getReferenceElement()
					        .getIdPart();
					// Get Diagnostic Report and associated Observations (using include)
					Bundle diagnosticReportBundle = fhirConfig.getFhirClient().search().forResource(DiagnosticReport.class)
					        .where(new TokenClientParam("_id").exactly().code(openelisDiagnosticReportUuid))
					        .include(DiagnosticReport.INCLUDE_RESULT).include(DiagnosticReport.INCLUDE_SUBJECT)
					        .returnBundle(Bundle.class).execute();
					
					DiagnosticReport diagnosticReport = (DiagnosticReport) diagnosticReportBundle.getEntryFirstRep()
					        .getResource();
					Coding diagnosticReportCode = diagnosticReport.getCode().getCodingFirstRep();
					if (diagnosticReportCode.getSystem().equals(LOINC_SYSTEM)) {
						List<Reference> results = new ArrayList<>();
						if (!allExistingLoincCodes.contains(diagnosticReportCode.getCode())) {
							// save Observation
							for (Bundle.BundleEntryComponent entry : diagnosticReportBundle.getEntry()) {
								if (entry.hasResource()) {
									if (ResourceType.Observation.equals(entry.getResource().getResourceType())) {
										Observation newObs = (Observation) entry.getResource();
										newObs.setEncounter(encounterReference);
										newObs.setBasedOn(basedOn);
										Concept orderedConcept = orderedConceptForResult(newObs, ordersFor(basedOn));
										if (orderedConcept != null) {
											newObs.getCode().getCoding().add(0,
											    new Coding().setCode(orderedConcept.getUuid()));
										}
										newObs = observationService.create(newObs);
										createObsGroup(newObs);
										Reference obsRef = new Reference();
										obsRef.setReference(
										    ResourceType.Observation + "/" + newObs.getIdElement().getIdPart());
										results.add(obsRef);
									}
								}
							}
							diagnosticReport.setResult(results);
							diagnosticReport.setEncounter(encounterReference);
							diagnosticReport = diagnosticReportService.create(diagnosticReport);
							openmrsTask.addOutput()
							        .setValue(new Reference().setType(FhirConstants.DIAGNOSTIC_REPORT)
							                .setReference(diagnosticReport.getIdElement().getIdPart()))
							        .setType(diagnosticReport.getCode());
							taskOutPutUpdated = true;
						}
					}
				}
			}
			catch (Exception e) {}
		}
		return taskOutPutUpdated;
	}
	
	private List<Order> ordersFor(List<Reference> basedOn) {
		List<Order> orders = new ArrayList<>();
		for (Reference reference : basedOn) {
			Order order = orderService.getOrderByUuid(reference.getReferenceElement().getIdPart());
			if (order != null) {
				orders.add(order);
			}
		}
		return orders;
	}
	
	/**
	 * The ordered concept that carries the result's LOINC code, when exactly one ordered concept does.
	 * A LOINC code can be mapped on several concepts; the order says which of them the result is for.
	 */
	static Concept orderedConceptForResult(Observation result, List<Order> orders) {
		Set<String> loincCodes = new HashSet<>();
		for (Coding coding : result.getCode().getCoding()) {
			if (LOINC_SYSTEM.equals(coding.getSystem()) && coding.getCode() != null) {
				loincCodes.add(coding.getCode());
			}
		}
		Set<Concept> carriers = new HashSet<>();
		for (Order order : orders) {
			Concept concept = order.getConcept();
			if (concept != null && carriesLoinc(concept, loincCodes)) {
				carriers.add(concept);
			}
		}
		return carriers.size() == 1 ? carriers.iterator().next() : null;
	}
	
	private static boolean carriesLoinc(Concept concept, Set<String> loincCodes) {
		for (ConceptMap map : concept.getConceptMappings()) {
			if (map.getConceptReferenceTerm() != null && map.getConceptReferenceTerm().getConceptSource() != null
			        && "LOINC".equalsIgnoreCase(map.getConceptReferenceTerm().getConceptSource().getName())
			        && loincCodes.contains(map.getConceptReferenceTerm().getCode())) {
				return true;
			}
		}
		return false;
	}
	
	void createObsGroup(Observation fhirObservation) {
		try {
			if (!config.createObsGroup()) {
				return;
			}
			if (fhirObservation == null || fhirObservation.getIdElement() == null) {
				return;
			}
			String obsUuid = fhirObservation.getIdElement().getIdPart();
			Obs newOpenmrsObs = observationDao.get(obsUuid);
			if (newOpenmrsObs == null) {
				return;
			}
			
			Concept obsConcept = newOpenmrsObs.getConcept();
			Encounter encounter = newOpenmrsObs.getEncounter();
			if (obsConcept == null || encounter == null) {
				return;
			}
			
			FormObsGroupResolver.Placement placement = getFormObsGroupResolver().resolve(encounter, newOpenmrsObs);
			if (placement != null) {
				placeAsInForm(newOpenmrsObs, encounter, placement);
				return;
			}
			
			List<ConceptSet> parentSets = conceptService.getSetsContainingConcept(obsConcept);
			if (parentSets == null || parentSets.isEmpty()) {
				return;
			}
			
			for (ConceptSet conceptSet : parentSets) {
				Concept panelSet = conceptSet.getConceptSet();
				if (panelSet == null || panelSet.getName() == null || panelSet.getName().getName() == null) {
					continue;
				}
				if (!panelSet.getName().getName().toLowerCase().contains("panel")) {
					continue;
				}
				
				Obs existingGroup = null;
				for (Obs encObs : encounter.getObsAtTopLevel(false)) {
					if (panelSet.equals(encObs.getConcept())) {
						existingGroup = encObs;
						break;
					}
				}
				
				Obs obsGroup = existingGroup != null ? existingGroup : newObsGroup(panelSet, encounter, newOpenmrsObs);
				obsGroup.addGroupMember(newOpenmrsObs);
				obsService.saveObs(obsGroup, "Grouping obs under panel " + panelSet.getName().getName());
			}
		}
		catch (Exception e) {
			log.error("Could not create obs group : " + e.toString() + getStackTrace(e));
		}
	}
	
	private void placeAsInForm(Obs obs, Encounter encounter, FormObsGroupResolver.Placement placement) {
		if (placement.isTopLevel()) {
			return;
		}
		Obs obsGroup = placement.getExistingGroup();
		if (obsGroup == null) {
			Concept groupConcept = conceptService.getConcept(placement.getGroupConceptId());
			if (groupConcept == null) {
				return;
			}
			obsGroup = newObsGroup(groupConcept, encounter, obs);
		}
		obsGroup.addGroupMember(obs);
		obsService.saveObs(obsGroup, "Grouping obs as in form " + encounter.getForm().getUuid());
	}
	
	private Obs newObsGroup(Concept groupConcept, Encounter encounter, Obs member) {
		Obs obsGroup = new Obs();
		obsGroup.setConcept(groupConcept);
		obsGroup.setEncounter(encounter);
		obsGroup.setPerson(member.getPerson());
		obsGroup.setObsDatetime(member.getObsDatetime());
		obsGroup.setLocation(member.getLocation());
		return obsGroup;
	}
	
	private FormObsGroupResolver getFormObsGroupResolver() {
		if (formObsGroupResolver == null) {
			formObsGroupResolver = new FormObsGroupResolver(conceptService);
		}
		return formObsGroupResolver;
	}
	
	@Override
	public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
		this.applicationContext = applicationContext;
	}
}
