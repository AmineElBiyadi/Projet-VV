package com.sgitu.g4.service.detection;

import com.sgitu.g4.config.DetectionProperties;
import com.sgitu.g4.entity.Arret;
import com.sgitu.g4.entity.Mission;
import com.sgitu.g4.entity.Trajet;
import com.sgitu.g4.entity.TrajetArret;
import com.sgitu.g4.repository.TrajetArretRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RouteDeviationDetectorTest {

	private static final Long TRAJET_ID = 42L;
	private static final int MAX_DEVIATION_METERS = 150;

	@Mock
	private TrajetArretRepository trajetArretRepository;

	@Mock
	private DetectionProperties detectionProperties;

	@InjectMocks
	private RouteDeviationDetector detector;

	@Test
	void returnsEmptyWhenPointIsWithinDeviationThreshold() {
		givenRouteWithTwoStops();

		Optional<DeviationDetectionResult> result = detector.detect(
				missionWithRoute(), new BigDecimal("35.005"), new BigDecimal("-4.999"));

		assertTrue(result.isEmpty());
	}

	@Test
	void detectsDeviationWhenPointIsOutsideThreshold() {
		givenRouteWithTwoStops();

		DeviationDetectionResult result = detector.detect(
				missionWithRoute(), new BigDecimal("35.005"), new BigDecimal("-4.997"))
				.orElseThrow();

		assertTrue(result.distanceMeters() > MAX_DEVIATION_METERS);
		assertTrue(result.details().contains("seuil 150 m"));
		assertTrue(result.details().contains("trajet T-42"));
		verify(trajetArretRepository).findByTrajetIdOrderBySequenceOrderAsc(TRAJET_ID);
	}

	@Test
	void returnsEmptyWhenCoordinatesAreMissing() {
		Optional<DeviationDetectionResult> result = detector.detect(
				missionWithRoute(), null, new BigDecimal("-5.0"));

		assertTrue(result.isEmpty());
		verifyNoInteractions(trajetArretRepository);
	}

	@Test
	void returnsEmptyWhenMissionHasNoRoute() {
		Mission mission = Mission.builder().build();

		Optional<DeviationDetectionResult> result = detector.detect(
				mission, new BigDecimal("35.0"), new BigDecimal("-5.0"));

		assertTrue(result.isEmpty());
		verifyNoInteractions(trajetArretRepository);
	}

	@Test
	void returnsEmptyWhenRouteHasNoStopsWithCoordinates() {
		Trajet trajet = Trajet.builder().id(TRAJET_ID).code("T-42").build();
		Mission mission = Mission.builder().trajet(trajet).build();
		Arret stopWithoutCoordinates = Arret.builder()
				.id(1L)
				.code("A-1")
				.nom("Arrêt sans coordonnées")
				.longitude(new BigDecimal("-5.0"))
				.build();
		TrajetArret trajetArret = TrajetArret.builder()
				.arret(stopWithoutCoordinates)
				.sequenceOrder(1)
				.build();
		when(trajetArretRepository.findByTrajetIdOrderBySequenceOrderAsc(TRAJET_ID))
				.thenReturn(List.of(trajetArret));

		Optional<DeviationDetectionResult> result = detector.detect(
				mission, new BigDecimal("35.0"), new BigDecimal("-5.0"));

		assertTrue(result.isEmpty());
	}

	private void givenRouteWithTwoStops() {
		when(detectionProperties.getDeviationMaxMeters()).thenReturn(MAX_DEVIATION_METERS);
		when(trajetArretRepository.findByTrajetIdOrderBySequenceOrderAsc(TRAJET_ID))
				.thenReturn(List.of(
						trajetArret(1L, "A-1", "35.0", "-5.0"),
						trajetArret(2L, "A-2", "35.01", "-5.0")));
	}

	private static Mission missionWithRoute() {
		Trajet trajet = Trajet.builder().id(TRAJET_ID).code("T-42").build();
		return Mission.builder().trajet(trajet).build();
	}

	private static TrajetArret trajetArret(Long id, String code, String latitude, String longitude) {
		Arret arret = Arret.builder()
				.id(id)
				.code(code)
				.nom("Arrêt " + code)
				.latitude(new BigDecimal(latitude))
				.longitude(new BigDecimal(longitude))
				.build();
		return TrajetArret.builder().arret(arret).sequenceOrder(id.intValue()).build();
	}
}
