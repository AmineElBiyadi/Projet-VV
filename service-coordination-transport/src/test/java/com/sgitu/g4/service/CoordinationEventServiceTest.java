package com.sgitu.g4.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgitu.g4.config.CoordinationKafkaPublisher;
import com.sgitu.g4.dto.CancelMissionEventRequest;
import com.sgitu.g4.dto.CoordinationEventRequest;
import com.sgitu.g4.dto.CoordinationEventResponse;
import com.sgitu.g4.dto.DetectBreakdownRequest;
import com.sgitu.g4.dto.DetectDelayRequest;
import com.sgitu.g4.dto.DetectDeviationRequest;
import com.sgitu.g4.entity.CoordinationEventEntity;
import com.sgitu.g4.entity.CoordinationEventStatus;
import com.sgitu.g4.entity.CoordinationEventType;
import com.sgitu.g4.entity.Mission;
import com.sgitu.g4.entity.StatutMission;
import com.sgitu.g4.exception.BadRequestException;
import com.sgitu.g4.exception.ResourceNotFoundException;
import com.sgitu.g4.integration.G7VehicleClient;
import com.sgitu.g4.repository.CoordinationEventRepository;
import com.sgitu.g4.repository.MissionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CoordinationEventServiceTest {

	@Mock
	private CoordinationEventRepository eventRepository;

	@Mock
	private MissionRepository missionRepository;

	@Mock
	private MissionService missionService;

	@Mock
	private CoordinationKafkaPublisher kafkaPublisher;

	@Mock
	private ObjectMapper objectMapper;

	@Mock
	private G7VehicleClient g7VehicleClient;

	@Mock
	private G1MissionLifecyclePublisher g1MissionLifecyclePublisher;

	@Mock
	private G5ContractNotificationService g5ContractNotificationService;

	@Mock
	private SupervisionLogService supervisionLogService;

	@InjectMocks
	private CoordinationEventService service;

	@Test
	void createUsesDefaultStatusAndOccurredAtAndPublishesEvent() {
		CoordinationEventRequest request = newRequest();
		request.setType(CoordinationEventType.RETARD);
		request.setVehiculeId("BUS-101");
		request.setDescription("Retard détecté");
		request.setPayloadJson("{\"retardMinutes\":12}");
		stubSavedEventId(101L);

		CoordinationEventResponse response = service.create(request);

		assertEquals(101L, response.getId());
		assertEquals(CoordinationEventType.RETARD, response.getType());
		assertEquals(CoordinationEventStatus.SIGNALE, response.getStatus());
		assertNotNull(response.getOccurredAt());
		assertEquals("BUS-101", response.getVehiculeId());
		ArgumentCaptor<CoordinationEventEntity> entityCaptor = ArgumentCaptor.forClass(CoordinationEventEntity.class);
		verify(eventRepository).save(entityCaptor.capture());
		assertEquals(CoordinationEventStatus.SIGNALE, entityCaptor.getValue().getStatus());
		assertNotNull(entityCaptor.getValue().getOccurredAt());
		verify(kafkaPublisher).publish(response);
		verify(supervisionLogService).add("INFO", "EVENT", "RETARD id=101");
		verifyNoInteractions(missionRepository, missionService, g7VehicleClient,
				g1MissionLifecyclePublisher, g5ContractNotificationService);
	}

	@Test
	void createUsesRequestedStatusAndOccurredAtForExistingMission() {
		Instant occurredAt = Instant.parse("2026-11-30T12:00:00Z");
		Mission mission = Mission.builder().id(42L).vehiculeId("BUS-42").build();
		when(missionRepository.findById(42L)).thenReturn(Optional.of(mission));
		stubSavedEventId(102L);
		CoordinationEventRequest request = newRequest();
		request.setType(CoordinationEventType.DEVIATION);
		request.setStatus(CoordinationEventStatus.CONFIRME);
		request.setMissionId(42L);
		request.setOccurredAt(occurredAt);

		CoordinationEventResponse response = service.create(request);

		assertEquals(42L, response.getMissionId());
		assertEquals(CoordinationEventStatus.CONFIRME, response.getStatus());
		assertEquals(occurredAt, response.getOccurredAt());
		verify(missionRepository).findById(42L);
		verify(kafkaPublisher).publish(response);
	}

	@Test
	void createRejectsUnknownMissionWithoutSavingOrPublishing() {
		when(missionRepository.findById(404L)).thenReturn(Optional.empty());
		CoordinationEventRequest request = newRequest();
		request.setType(CoordinationEventType.PANNE);
		request.setMissionId(404L);

		ResourceNotFoundException exception = assertThrows(
				ResourceNotFoundException.class,
				() -> service.create(request));

		assertEquals("Mission introuvable : 404", exception.getMessage());
		verify(eventRepository, never()).save(any(CoordinationEventEntity.class));
		verifyNoInteractions(kafkaPublisher, supervisionLogService);
	}

	@Test
	void findByIdThrowsWhenEventDoesNotExist() {
		when(eventRepository.findById(404L)).thenReturn(Optional.empty());

		ResourceNotFoundException exception = assertThrows(
				ResourceNotFoundException.class,
				() -> service.findById(404L));

		assertEquals("Événement introuvable : 404", exception.getMessage());
	}

	@Test
	void findByIdReturnsMappedEventWhenPresent() {
		CoordinationEventEntity event = eventEntity(
				104L, CoordinationEventType.DEVIATION, CoordinationEventStatus.CONFIRME);
		when(eventRepository.findById(104L)).thenReturn(Optional.of(event));

		CoordinationEventResponse response = service.findById(104L);

		assertEquals(104L, response.getId());
		assertEquals(CoordinationEventType.DEVIATION, response.getType());
		assertEquals(CoordinationEventStatus.CONFIRME, response.getStatus());
		assertEquals("BUS-104", response.getVehiculeId());
	}

	@Test
	void listAndFilterMethodsReturnMappedEvents() {
		CoordinationEventEntity event = eventEntity(
				105L, CoordinationEventType.DEVIATION, CoordinationEventStatus.TRAITE);
		when(eventRepository.findAllByOrderByOccurredAtDesc()).thenReturn(List.of(event));
		when(eventRepository.findByTypeOrderByOccurredAtDesc(CoordinationEventType.DEVIATION))
				.thenReturn(List.of(event));
		when(eventRepository.findByStatusOrderByOccurredAtDesc(CoordinationEventStatus.TRAITE))
				.thenReturn(List.of(event));

		List<CoordinationEventResponse> all = service.findAll();
		List<CoordinationEventResponse> byType = service.byType(CoordinationEventType.DEVIATION);
		List<CoordinationEventResponse> byStatus = service.byStatus(CoordinationEventStatus.TRAITE);

		assertEquals(105L, all.get(0).getId());
		assertEquals(CoordinationEventType.DEVIATION, byType.get(0).getType());
		assertEquals(CoordinationEventStatus.TRAITE, byStatus.get(0).getStatus());
		verify(eventRepository).findAllByOrderByOccurredAtDesc();
		verify(eventRepository).findByTypeOrderByOccurredAtDesc(CoordinationEventType.DEVIATION);
		verify(eventRepository).findByStatusOrderByOccurredAtDesc(CoordinationEventStatus.TRAITE);
	}

	@Test
	void detectDelayPersistsAndPublishesUsingCauseWhenStopIsBlank() throws JsonProcessingException {
		Mission mission = mission(42L, "BUS-42", StatutMission.EN_COURS);
		when(missionRepository.findById(42L)).thenReturn(Optional.of(mission));
		when(g7VehicleClient.fetchStatus("BUS-42")).thenReturn(Map.of("statut", "EN_SERVICE"));
		stubJsonSerialization();
		stubSavedEventId(106L);
		DetectDelayRequest request = new DetectDelayRequest();
		request.setMissionId(42L);
		request.setRetardMinutes(12);
		request.setCause("Incident sur le trajet");
		request.setArret(" ");

		CoordinationEventResponse response = service.detectDelay(request);

		assertEquals(CoordinationEventType.RETARD, response.getType());
		assertEquals("Incident sur le trajet", response.getDescription());
		assertEquals(CoordinationEventStatus.SIGNALE, response.getStatus());
		verify(g1MissionLifecyclePublisher).publishDelayAlert(mission, 12, "Incident sur le trajet");
		verify(g5ContractNotificationService).postDelayAlert(mission, 12, "Incident sur le trajet");
		verify(kafkaPublisher).publish(response);

		// Le JSON sérialisé est bien celui enregistré avec l'événement.
		assertEquals("{\"serialized\":true}", response.getPayloadJson());
		ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
		verify(objectMapper).writeValueAsString(payloadCaptor.capture());
		Map<?, ?> payload = (Map<?, ?>) payloadCaptor.getValue();
		assertEquals(12, payload.get("retardMinutes"));
		assertEquals("Incident sur le trajet", payload.get("cause"));
		assertEquals(Map.of("statut", "EN_SERVICE"), payload.get("vehiculeStatut"));
	}

	@Test
	void detectDelayUsesProvidedStopForNotifications() throws JsonProcessingException {
		Mission mission = mission(43L, "BUS-43", StatutMission.EN_COURS);
		when(missionRepository.findById(43L)).thenReturn(Optional.of(mission));
		when(g7VehicleClient.fetchStatus("BUS-43")).thenReturn(Map.of("statut", "EN_SERVICE"));
		stubJsonSerialization();
		stubSavedEventId(107L);
		DetectDelayRequest request = new DetectDelayRequest();
		request.setMissionId(43L);
		request.setRetardMinutes(8);
		request.setCause("Retard mesuré");
		request.setArret("Gare Centrale");

		service.detectDelay(request);

		verify(g1MissionLifecyclePublisher).publishDelayAlert(mission, 8, "Gare Centrale");
		verify(g5ContractNotificationService).postDelayAlert(mission, 8, "Gare Centrale");
	}

	@Test
	void detectDelayRejectsUnknownMission() {
		when(missionRepository.findById(404L)).thenReturn(Optional.empty());
		DetectDelayRequest request = new DetectDelayRequest();
		request.setMissionId(404L);

		assertThrows(ResourceNotFoundException.class, () -> service.detectDelay(request));

		verify(eventRepository, never()).save(any(CoordinationEventEntity.class));
		verifyNoInteractions(g7VehicleClient, kafkaPublisher, g1MissionLifecyclePublisher,
				g5ContractNotificationService, supervisionLogService);
	}

	@Test
	void detectDeviationPersistsEventAndNotifiesConsumers() throws JsonProcessingException {
		Mission mission = mission(44L, "BUS-44", StatutMission.EN_COURS);
		when(missionRepository.findById(44L)).thenReturn(Optional.of(mission));
		when(g7VehicleClient.fetchStatus("BUS-44")).thenReturn(Map.of("statut", "EN_SERVICE"));
		stubJsonSerialization();
		stubSavedEventId(108L);
		DetectDeviationRequest request = new DetectDeviationRequest();
		request.setMissionId(44L);
		request.setDetails("Écart du trajet officiel");
		request.setEcartMetres(320);

		CoordinationEventResponse response = service.detectDeviation(request);

		assertEquals(CoordinationEventType.DEVIATION, response.getType());
		assertEquals("Écart du trajet officiel", response.getDescription());
		verify(g1MissionLifecyclePublisher).publishRouteDeviation(mission, "Écart du trajet officiel");
		verify(g5ContractNotificationService).postRouteDeviation(mission, "Écart du trajet officiel");
		verify(kafkaPublisher).publish(response);
	}

	@Test
	void detectBreakdownPersistsEventWithoutMission() throws JsonProcessingException {
		when(g7VehicleClient.fetchStatus("BUS-45")).thenReturn(Map.of("statut", "PANNE"));
		stubJsonSerialization();
		stubSavedEventId(109L);
		DetectBreakdownRequest request = new DetectBreakdownRequest();
		request.setVehiculeId("BUS-45");
		request.setSymptomes("Moteur immobilisé");

		CoordinationEventResponse response = service.detectBreakdown(request);

		assertEquals(CoordinationEventType.PANNE, response.getType());
		assertEquals(CoordinationEventStatus.SIGNALE, response.getStatus());
		assertNull(response.getMissionId());
		assertEquals("BUS-45", response.getVehiculeId());
		verifyNoInteractions(missionRepository);
		verify(g5ContractNotificationService).postVehicleBreakdown("BUS-45", null);
		verify(kafkaPublisher).publish(response);
	}

	@Test
	void detectBreakdownLinksExistingMission() throws JsonProcessingException {
		Mission mission = mission(46L, "BUS-46", StatutMission.EN_COURS);
		when(missionRepository.findById(46L)).thenReturn(Optional.of(mission));
		when(g7VehicleClient.fetchStatus("BUS-46")).thenReturn(Map.of("statut", "PANNE"));
		stubJsonSerialization();
		stubSavedEventId(110L);
		DetectBreakdownRequest request = new DetectBreakdownRequest();
		request.setMissionId(46L);
		request.setVehiculeId("BUS-46");
		request.setSymptomes("Moteur immobilisé");

		CoordinationEventResponse response = service.detectBreakdown(request);

		assertEquals(46L, response.getMissionId());
		verify(g5ContractNotificationService).postVehicleBreakdown("BUS-46", mission);
	}

	@Test
	void cancelMissionEventAnnulsMissionAndPublishesEvent() throws JsonProcessingException {
		Mission activeMission = mission(47L, "BUS-47", StatutMission.EN_COURS);
		Mission cancelledMission = mission(47L, "BUS-47", StatutMission.ANNULEE);
		AtomicInteger lookups = new AtomicInteger();
		when(missionRepository.findById(47L)).thenAnswer(invocation ->
				Optional.of(lookups.getAndIncrement() == 0 ? activeMission : cancelledMission));
		stubJsonSerialization();
		stubSavedEventId(111L);
		CancelMissionEventRequest request = new CancelMissionEventRequest();
		request.setMissionId(47L);
		request.setMotif("Trajet interrompu");
		request.setNotifierG1(true);

		CoordinationEventResponse response = service.cancelMissionEvent(request);

		assertEquals(CoordinationEventType.ANNULATION_MISSION, response.getType());
		assertEquals(CoordinationEventStatus.TRAITE, response.getStatus());
		assertEquals(47L, response.getMissionId());
		assertEquals("Trajet interrompu", response.getDescription());
		verify(missionService).annuler(47L, true);
		verify(kafkaPublisher).publish(response);
	}

	@Test
	void cancelMissionEventRejectsClosedMissionWithoutSideEffects() {
		when(missionRepository.findById(48L))
				.thenReturn(Optional.of(mission(48L, "BUS-48", StatutMission.CLOTUREE)));
		CancelMissionEventRequest request = new CancelMissionEventRequest();
		request.setMissionId(48L);

		BadRequestException exception = assertThrows(
				BadRequestException.class,
				() -> service.cancelMissionEvent(request));

		assertEquals("Mission déjà clôturée", exception.getMessage());
		verify(missionService, never()).annuler(48L, false);
		verify(eventRepository, never()).save(any(CoordinationEventEntity.class));
		verifyNoInteractions(kafkaPublisher, supervisionLogService);
	}

	@Test
	void detectionSerializationFailureReturnsBadRequestWithoutSavingEvent() throws JsonProcessingException {
		Mission mission = mission(49L, "BUS-49", StatutMission.EN_COURS);
		when(missionRepository.findById(49L)).thenReturn(Optional.of(mission));
		when(g7VehicleClient.fetchStatus("BUS-49")).thenReturn(Map.of("statut", "EN_SERVICE"));
		when(objectMapper.writeValueAsString(any()))
				.thenThrow(new JsonProcessingException("serialization error") {});
		DetectDeviationRequest request = new DetectDeviationRequest();
		request.setMissionId(49L);
		request.setDetails("Écart");

		BadRequestException exception = assertThrows(
				BadRequestException.class,
				() -> service.detectDeviation(request));

		assertEquals("Payload JSON : serialization error", exception.getMessage());
		verify(eventRepository, never()).save(any(CoordinationEventEntity.class));
		verifyNoInteractions(kafkaPublisher, g1MissionLifecyclePublisher,
				g5ContractNotificationService, supervisionLogService);
	}

	private void stubSavedEventId(Long id) {
		when(eventRepository.save(any(CoordinationEventEntity.class))).thenAnswer(invocation -> {
			CoordinationEventEntity event = invocation.getArgument(0);
			event.setId(id);
			return event;
		});
	}

	private void stubJsonSerialization() throws JsonProcessingException {
		when(objectMapper.writeValueAsString(any())).thenReturn("{\"serialized\":true}");
	}

	private static CoordinationEventEntity eventEntity(
			Long id, CoordinationEventType type, CoordinationEventStatus status) {
		return CoordinationEventEntity.builder()
				.id(id)
				.type(type)
				.status(status)
				.vehiculeId("BUS-" + id)
				.description("Événement " + id)
				.occurredAt(Instant.parse("2026-11-30T12:00:00Z"))
				.build();
	}

	private static Mission mission(Long id, String vehiculeId, StatutMission statut) {
		return Mission.builder()
				.id(id)
				.vehiculeId(vehiculeId)
				.statut(statut)
				.build();
	}

	private static CoordinationEventRequest newRequest() {
		return new CoordinationEventRequest();
	}
}
