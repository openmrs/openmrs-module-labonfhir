package org.openmrs.module.labonfhir.api.scheduler;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;

import java.util.Arrays;
import java.util.Collections;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Observation;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.ConceptMap;
import org.openmrs.ConceptMapType;
import org.openmrs.ConceptReferenceTerm;
import org.openmrs.ConceptSource;
import org.openmrs.Order;
import org.openmrs.TestOrder;

public class FetchTaskUpdatesOrderedConceptTest {
	
	private static final String LOINC = "http://loinc.org";
	
	private final ConceptSource loincSource = source("LOINC");
	
	@Test
	public void shouldPickTheOrderedConceptThatCarriesTheResultCode() {
		Concept tpha = concept(1031, loincSource, "8041-6");
		
		Concept picked = FetchTaskUpdates.orderedConceptForResult(result("8041-6"), Collections.singletonList(order(tpha)));
		
		assertThat(picked, sameInstance(tpha));
	}
	
	@Test
	public void shouldPickNothingWhenNoOrderedConceptCarriesTheResultCode() {
		Concept ferritin = concept(161511, loincSource, "2276-4");
		
		Concept picked = FetchTaskUpdates.orderedConceptForResult(result("8041-6"),
		    Collections.singletonList(order(ferritin)));
		
		assertThat(picked, nullValue());
	}
	
	@Test
	public void shouldPickNothingWhenTwoOrderedConceptsCarryTheResultCode() {
		Concept tpha = concept(1031, loincSource, "8041-6");
		Concept tphaQualitative = concept(1032, loincSource, "8041-6");
		
		Concept picked = FetchTaskUpdates.orderedConceptForResult(result("8041-6"),
		    Arrays.<Order> asList(order(tpha), order(tphaQualitative)));
		
		assertThat(picked, nullValue());
	}
	
	@Test
	public void shouldIgnoreTheSameCodeFromAnotherSource() {
		Concept other = concept(1031, source("CIEL"), "8041-6");
		
		Concept picked = FetchTaskUpdates.orderedConceptForResult(result("8041-6"), Collections.singletonList(order(other)));
		
		assertThat(picked, nullValue());
	}
	
	@Test
	public void shouldPickTheMatchingOrderAmongSeveralOrders() {
		Concept ferritin = concept(161511, loincSource, "2276-4");
		Concept tpha = concept(1031, loincSource, "8041-6");
		
		Concept picked = FetchTaskUpdates.orderedConceptForResult(result("8041-6"),
		    Arrays.<Order> asList(order(ferritin), order(tpha)));
		
		assertThat(picked, sameInstance(tpha));
	}
	
	private static Observation result(String loincCode) {
		Observation observation = new Observation();
		observation.setCode(new CodeableConcept().addCoding(new Coding(LOINC, loincCode, null)));
		return observation;
	}
	
	private static Order order(Concept concept) {
		TestOrder order = new TestOrder();
		order.setConcept(concept);
		return order;
	}
	
	private static Concept concept(int id, ConceptSource source, String code) {
		Concept concept = new Concept(id);
		ConceptReferenceTerm term = new ConceptReferenceTerm(source, code, null);
		concept.addConceptMapping(new ConceptMap(term, new ConceptMapType()));
		return concept;
	}
	
	private static ConceptSource source(String name) {
		ConceptSource source = new ConceptSource();
		source.setName(name);
		return source;
	}
}
