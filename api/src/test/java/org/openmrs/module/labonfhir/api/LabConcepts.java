package org.openmrs.module.labonfhir.api;

import java.util.HashMap;
import java.util.Map;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.openmrs.Concept;
import org.openmrs.module.fhir2.api.translators.ConceptTranslator;

/**
 * A ConceptTranslator over a few lab concepts that reads a code the way fhir2 does: the first
 * coding that maps to a concept wins, a coding without a system is a concept uuid, and a code that
 * maps to none gives null. Troponin carries two LOINC codes, as several OpenMRS lab concepts do.
 */
public class LabConcepts implements ConceptTranslator {
	
	public static final String LOINC = "http://loinc.org";
	
	public static final String HAEMOGLOBIN = "hb-uuid";
	
	public static final String HAEMATOCRIT = "hct-uuid";
	
	public static final String TROPONIN = "trop-uuid";
	
	public static final String POSITIVE = "positive-uuid";
	
	public static final String NEGATIVE = "negative-uuid";
	
	private final Map<String, Concept> byCoding = new HashMap<>();
	
	public LabConcepts() {
		concept(HAEMOGLOBIN, "718-7");
		concept(HAEMATOCRIT, "4544-3");
		concept(TROPONIN, "42757-5", "10839-9");
		concept(POSITIVE, "LA6576-8");
		concept(NEGATIVE, "LA6577-6");
	}
	
	private void concept(String uuid, String... loincCodes) {
		Concept concept = new Concept();
		concept.setUuid(uuid);
		byCoding.put(key(null, uuid), concept);
		for (String code : loincCodes) {
			byCoding.put(key(LOINC, code), concept);
		}
	}
	
	@Override
	public Concept toOpenmrsType(CodeableConcept code) {
		if (code == null) {
			return null;
		}
		for (Coding coding : code.getCoding()) {
			Concept concept = byCoding.get(key(coding.getSystem(), coding.getCode()));
			if (concept != null) {
				return concept;
			}
		}
		return null;
	}
	
	@Override
	public CodeableConcept toFhirResource(Concept concept) {
		throw new UnsupportedOperationException();
	}
	
	private static String key(String system, String code) {
		return system + "|" + code;
	}
}
