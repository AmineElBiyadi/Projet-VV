package com.sgitu.g4.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sgitu.g4.dto.DetectIncidentRequest;
import com.sgitu.g4.dto.G9IncidentKafkaMessage;
import com.sgitu.g4.entity.Ligne;
import com.sgitu.g4.entity.Mission;
import com.sgitu.g4.entity.MissionIncidentImpact;
import com.sgitu.g4.entity.StatutMission;
import com.sgitu.g4.exception.BadRequestException;
import com.sgitu.g4.exception.ResourceNotFoundException;
import com.sgitu.g4.integration.G7VehicleClient;
import com.sgitu.g4.integration.G9IncidentClient;
import com.sgitu.g4.repository.MissionIncidentImpactRepository;
import com.sgitu.g4.repository.MissionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class IncidentImpactServiceTest {

	@Mock MissionIncidentImpactRepository impactRepository;
	@Mock MissionRepository missionRepository;
	@Mock G7VehicleClient g7VehicleClient;
	@Mock G9IncidentClient g9IncidentClient;
	@Mock G5ContractNotificationService g5;
	@Mock VehiculeReferentielService vehicules;
	@Mock SupervisionLogService logs;

	private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

	IncidentImpactService service;

	@BeforeEach
	void setUp() {
		service = new IncidentImpactService(impactRepository, missionRepository, objectMapper,
				g7VehicleClient, g9IncidentClient, g5, vehicules, logs);
	}

	@Test
	void confirmeAlerteG5EtMarqueLeVehiculeSurLaMissionEnCours() throws Exception {
		echoSave();
		missions(mission(1L, StatutMission.PLANIFIEE), mission(2L, StatutMission.EN_COURS));
		G9IncidentKafkaMessage message = message("CONFIRME");
		message.setTimestamp(LocalDateTime.of(2026, 1, 2, 10, 30));

		var response = service.recordFromG9Kafka(message, "raw");

		assertEquals(2L, response.getMissionId());
		assertEquals("REF-1", response.getG9ReferenceIncident());
		assertEquals(Instant.parse("2026-01-02T10:30:00Z"), response.getOccurredAt());
		verify(g5).postIncidentConfirmed("L1", "Panne moteur");
		verify(vehicules).markIncidentFromG9("BUS-1");

		// Le message G9 d'origine est conservé dans payloadJson.
		JsonNode payload = objectMapper.readTree(response.getPayloadJson());
		assertEquals("REF-1", payload.get("referenceIncident").asText());
		assertEquals("CONFIRME", payload.get("g9Statut").asText());
		assertEquals("BUS-1", payload.get("vehiculeId").asText());
		assertEquals("raw", payload.get("rawMessage").asText());

		// Traçabilité : enregistrement de l'impact puis perturbation active.
		verify(logs).add("INFO", "INCIDENT-G9", "Impact enregistré mission=2 ref=REF-1 statut=CONFIRME");
		verify(logs).add(eq("INFO"), eq("INCIDENT-G9"), contains("CONFIRME ref=REF-1"));
	}

	@Test
	void confirmeUtiliseLaLigneDuMessageEtLeTypeSiDescriptionVide() {
		echoSave();
		missions();
		G9IncidentKafkaMessage message = message("CONFIRME");
		message.setLigneId(" L9 ");
		message.setDescription(" ");

		service.recordFromG9Kafka(message, "raw");

		verify(g5).postIncidentConfirmed("L9", "PANNE");
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void resoluRemetLeVehiculeSelonLaMission(boolean enCours) {
		echoSave();
		if (enCours) {
			missions(mission(2L, StatutMission.EN_COURS));
		} else {
			missions(mission(1L, StatutMission.CLOTUREE));
		}

		service.recordFromG9Kafka(message("RESOLU"), "raw");

		verify(vehicules).markNormalAfterIncidentResolved("BUS-1", enCours);
		verifyNoInteractions(g5);
		verify(logs).add(eq("INFO"), eq("INCIDENT-G9"), contains("RESOLU ref=REF-1"));
	}

	@ParameterizedTest
	@CsvSource({
			"REJETE,  INFO, REJETE ref=REF-1",
			"INCONNU, WARN, Statut G9 non géré ref=REF-1"
	})
	void rejeteOuStatutInconnuEnregistreSansAction(String statut, String niveau, String trace) {
		echoSave();
		missions();

		service.recordFromG9Kafka(message(statut), "raw");

		verify(impactRepository).save(any());
		verifyNoInteractions(g5, vehicules);
		// Sans action réseau, l'entrée de journal est la seule trace du traitement.
		verify(logs).add(eq(niveau), eq("INCIDENT-G9"), contains(trace));
	}

	/*
	 * Test de caractérisation : il décrit le comportement actuel, pas le
	 * comportement souhaité. Un même message G9 reçu deux fois (rejeu Kafka,
	 * doublon envoyé par G9) n'est pas reconnu : le service ne consulte pas
	 * findByG9ReferenceIncident, enregistre deux impacts et envoie deux alertes
	 * G5. Comportement à confirmer avec l'équipe G4 avant toute correction.
	 */
	@Test
	void memeMessageConfirmeRecuDeuxFoisEstTraiteDeuxFois() {
		echoSave();
		missions(mission(2L, StatutMission.EN_COURS));
		G9IncidentKafkaMessage message = message("CONFIRME");

		service.recordFromG9Kafka(message, "raw");
		service.recordFromG9Kafka(message, "raw");

		ArgumentCaptor<MissionIncidentImpact> saved = ArgumentCaptor.forClass(MissionIncidentImpact.class);
		verify(impactRepository, times(2)).save(saved.capture());
		assertEquals(List.of("REF-1", "REF-1"),
				saved.getAllValues().stream().map(MissionIncidentImpact::getG9ReferenceIncident).toList());
		verify(g5, times(2)).postIncidentConfirmed("L1", "Panne moteur");
		verify(vehicules, times(2)).markIncidentFromG9("BUS-1");
		verify(impactRepository, never()).findByG9ReferenceIncident(any());
	}

	@Test
	void referenceVideEstRefuseeSansEffet() {
		G9IncidentKafkaMessage message = message("CONFIRME");
		message.setReferenceIncident("  ");

		assertThrows(BadRequestException.class, () -> service.recordFromG9Kafka(message, "raw"));
		verifyNoInteractions(impactRepository, g5, vehicules);
	}

	@Test
	void demandeManuelleAccuseReceptionAG9() throws Exception {
		echoSave();
		missions(mission(2L, StatutMission.EN_COURS));
		when(g7VehicleClient.fetchStatus("BUS-1")).thenReturn(Map.of("statut", "EN_SERVICE"));
		DetectIncidentRequest request = new DetectIncidentRequest();
		request.setVehiculeId("BUS-1");
		request.setIncidentReference("REF-1");
		request.setResume("Choc");

		var response = service.recordFromRequest(request);

		assertEquals("CONFIRME", response.getG9Statut());
		verify(g9IncidentClient).acknowledgeCorrelation("REF-1", 10L);
		verify(g5).postIncidentConfirmed("L1", "Choc");
		verify(vehicules).markIncidentFromG9("BUS-1");

		// La demande et l'état G7 du véhicule sont conservés dans payloadJson.
		JsonNode payload = objectMapper.readTree(response.getPayloadJson());
		assertEquals("REF-1", payload.get("incidentReference").asText());
		assertEquals("Choc", payload.get("resume").asText());
		assertEquals("EN_SERVICE", payload.get("vehiculeStatut").get("statut").asText());
	}

	@Test
	void demandeAvecMissionInconnueEstRefusee() {
		DetectIncidentRequest request = new DetectIncidentRequest();
		request.setMissionId(99L);
		when(missionRepository.findById(99L)).thenReturn(Optional.empty());

		assertThrows(ResourceNotFoundException.class, () -> service.recordFromRequest(request));
		verifyNoInteractions(impactRepository, g9IncidentClient, g5);
	}

	@Test
	void lecturesRetournentLesImpacts() {
		MissionIncidentImpact impact = MissionIncidentImpact.builder().id(10L).build();
		when(impactRepository.findAllByOrderByOccurredAtDesc()).thenReturn(List.of(impact));
		when(impactRepository.findById(10L)).thenReturn(Optional.of(impact));
		when(missionRepository.existsById(2L)).thenReturn(true);
		when(impactRepository.findByMissionIdOrderByOccurredAtDesc(2L)).thenReturn(List.of(impact));

		assertEquals(10L, service.findAll().get(0).getId());
		assertEquals(10L, service.findById(10L).getId());
		assertEquals(10L, service.findByMissionId(2L).get(0).getId());
	}

	@Test
	void lecturesDeRessourcesAbsentesSontRefusees() {
		when(impactRepository.findById(10L)).thenReturn(Optional.empty());
		when(missionRepository.existsById(2L)).thenReturn(false);

		assertThrows(ResourceNotFoundException.class, () -> service.findById(10L));
		assertThrows(ResourceNotFoundException.class, () -> service.findByMissionId(2L));
	}

	private void echoSave() {
		when(impactRepository.save(any())).thenAnswer(invocation -> {
			MissionIncidentImpact impact = invocation.getArgument(0);
			impact.setId(10L);
			return impact;
		});
	}

	private void missions(Mission... missions) {
		when(missionRepository.findByVehiculeIdOrderByCreatedAtDesc("BUS-1")).thenReturn(List.of(missions));
	}

	private static Mission mission(Long id, StatutMission statut) {
		Ligne ligne = new Ligne();
		ligne.setCode("L1");
		Mission mission = new Mission();
		mission.setId(id);
		mission.setStatut(statut);
		mission.setLigne(ligne);
		return mission;
	}

	private static G9IncidentKafkaMessage message(String statut) {
		G9IncidentKafkaMessage message = new G9IncidentKafkaMessage();
		message.setReferenceIncident("REF-1");
		message.setStatut(statut);
		message.setType("PANNE");
		message.setVehiculeId("BUS-1");
		message.setDescription("Panne moteur");
		return message;
	}
}