package com.sgitu.g4.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgitu.g4.dto.LigneRequest;
import com.sgitu.g4.dto.MissionRequest;
import com.sgitu.g4.entity.StatutMission;
import com.sgitu.g4.repository.AuditLogRepository;
import com.sgitu.g4.repository.LigneRepository;
import com.sgitu.g4.repository.MissionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MissionVehicleConflictIntegrationTest {

	private static final String VEHICULE_UUID = "00000000-0000-4000-8000-000000000001";
	private static final String PLANNED_VEHICULE_UUID = "00000000-0000-4000-8000-000000000002";
	private static final String CLOSING_VEHICULE_UUID = "00000000-0000-4000-8000-000000000003";
	private static final String CANCELLING_VEHICULE_UUID = "00000000-0000-4000-8000-000000000004";
	private static final String CONFLICT_LINE_CODE = "MIS-L1";
	private static final String PLANNED_LINE_CODE = "LIFE-PLAN-1";
	private static final String CLOSING_LINE_CODE = "LIFE-CLOSE-1";
	private static final String CANCELLING_LINE_CODE = "LIFE-CANCEL-1";
	private static final List<String> TEST_VEHICLE_IDS = List.of(
			VEHICULE_UUID, PLANNED_VEHICULE_UUID, CLOSING_VEHICULE_UUID, CANCELLING_VEHICULE_UUID);
	private static final List<String> TEST_LINE_CODES = List.of(
			CONFLICT_LINE_CODE, PLANNED_LINE_CODE, CLOSING_LINE_CODE, CANCELLING_LINE_CODE);

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private MissionRepository missionRepository;

	@Autowired
	private LigneRepository ligneRepository;

	@Autowired
	private AuditLogRepository auditLogRepository;

	@AfterEach
	void cleanupTestData() {
		TEST_VEHICLE_IDS.forEach(vehiculeId -> missionRepository.deleteAll(
				missionRepository.findByVehiculeIdOrderByCreatedAtDesc(vehiculeId)));
		TEST_LINE_CODES.forEach(code ->
				ligneRepository.findByCodeIgnoreCase(code).ifPresent(ligneRepository::delete));
		auditLogRepository.deleteAll();
	}

	@Test
	void logs_estPublic() throws Exception {
		mockMvc.perform(get("/api/g4/logs"))
				.andExpect(status().isOk());
	}

	@Test
	@WithMockUser(username = "admin.technique", roles = { "G4_OPERATOR", "DISPATCHER" })
	void deuxMissionsEnCoursMemeVehicule_retourne409() throws Exception {
		LigneRequest ligne = new LigneRequest();
		ligne.setCode(CONFLICT_LINE_CODE);
		ligne.setNom("Ligne mission test");
		ligne.setActive(true);
		String ligneBody = mockMvc.perform(post("/api/g4/lignes")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(ligne)))
				.andExpect(status().isCreated())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Long ligneId = objectMapper.readTree(ligneBody).get("id").asLong();

		MissionRequest first = missionRequest(ligneId, VEHICULE_UUID, StatutMission.EN_COURS);
		mockMvc.perform(post("/api/g4/missions")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(first)))
				.andExpect(status().isCreated());

		MissionRequest second = missionRequest(ligneId, VEHICULE_UUID, StatutMission.EN_COURS);
		mockMvc.perform(post("/api/g4/missions")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(second)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error").value("CONFLICT"));
	}

	@Test
	@WithMockUser(username = "admin.technique", roles = { "G4_ADMIN" })
	void cloturerMissionPlanifiee_retourne400EtConserveLeStatut() throws Exception {
		LigneRequest ligne = new LigneRequest();
		ligne.setCode(PLANNED_LINE_CODE);
		ligne.setNom("Ligne lifecycle test");
		ligne.setActive(true);
		String ligneBody = mockMvc.perform(post("/api/g4/lignes")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(ligne)))
				.andExpect(status().isCreated())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Long ligneId = objectMapper.readTree(ligneBody).get("id").asLong();

		MissionRequest request = missionRequest(
				ligneId, PLANNED_VEHICULE_UUID, StatutMission.PLANIFIEE);
		String missionBody = mockMvc.perform(post("/api/g4/missions")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isCreated())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Long missionId = objectMapper.readTree(missionBody).get("id").asLong();

		mockMvc.perform(post("/api/g4/missions/{missionId}/cloturer", missionId))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error").value("BAD_REQUEST"));

		mockMvc.perform(get("/api/g4/missions/{missionId}", missionId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.statut").value("PLANIFIEE"));
	}

	@Test
	@WithMockUser(username = "admin.technique", roles = { "G4_ADMIN" })
	void cloturerMissionEnCours_metAJourStatutEtDateDeFin() throws Exception {
		LigneRequest ligne = new LigneRequest();
		ligne.setCode(CLOSING_LINE_CODE);
		ligne.setNom("Ligne lifecycle test");
		ligne.setActive(true);
		String ligneBody = mockMvc.perform(post("/api/g4/lignes")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(ligne)))
				.andExpect(status().isCreated())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Long ligneId = objectMapper.readTree(ligneBody).get("id").asLong();

		MissionRequest request = missionRequest(
				ligneId, CLOSING_VEHICULE_UUID, StatutMission.EN_COURS);
		String missionBody = mockMvc.perform(post("/api/g4/missions")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isCreated())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Long missionId = objectMapper.readTree(missionBody).get("id").asLong();

		String closeBody = mockMvc.perform(post("/api/g4/missions/{missionId}/cloturer", missionId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.statut").value("CLOTUREE"))
				.andExpect(jsonPath("$.endedAt").isNotEmpty())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Instant endedAt = Instant.parse(objectMapper.readTree(closeBody).get("endedAt").asText());

		String persistedMission = mockMvc.perform(get("/api/g4/missions/{missionId}", missionId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.statut").value("CLOTUREE"))
				.andExpect(jsonPath("$.endedAt").isNotEmpty())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Instant persistedEndedAt = Instant.parse(objectMapper.readTree(persistedMission).get("endedAt").asText());

		assertTrue(
				Duration.between(endedAt, persistedEndedAt).abs().compareTo(Duration.ofNanos(1_000)) <= 0,
				"Persisted endedAt should match the closure response within H2's microsecond precision");

		mockMvc.perform(post("/api/g4/missions/{missionId}/annuler", missionId))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error").value("BAD_REQUEST"));

		mockMvc.perform(get("/api/g4/missions/{missionId}", missionId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.statut").value("CLOTUREE"));
	}

	@Test
	@WithMockUser(username = "admin.technique", roles = { "G4_ADMIN" })
	void annulerMissionPlanifiee_metAJourStatutEtDateDeFin() throws Exception {
		LigneRequest ligne = new LigneRequest();
		ligne.setCode(CANCELLING_LINE_CODE);
		ligne.setNom("Ligne lifecycle test");
		ligne.setActive(true);
		String ligneBody = mockMvc.perform(post("/api/g4/lignes")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(ligne)))
				.andExpect(status().isCreated())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Long ligneId = objectMapper.readTree(ligneBody).get("id").asLong();

		MissionRequest request = missionRequest(
				ligneId, CANCELLING_VEHICULE_UUID, StatutMission.PLANIFIEE);
		String missionBody = mockMvc.perform(post("/api/g4/missions")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isCreated())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Long missionId = objectMapper.readTree(missionBody).get("id").asLong();

		String cancelBody = mockMvc.perform(post("/api/g4/missions/{missionId}/annuler", missionId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.statut").value("ANNULEE"))
				.andExpect(jsonPath("$.endedAt").isNotEmpty())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Instant endedAt = Instant.parse(objectMapper.readTree(cancelBody).get("endedAt").asText());

		String persistedMission = mockMvc.perform(get("/api/g4/missions/{missionId}", missionId))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.statut").value("ANNULEE"))
				.andExpect(jsonPath("$.endedAt").isNotEmpty())
				.andReturn()
				.getResponse()
				.getContentAsString();
		Instant persistedEndedAt = Instant.parse(objectMapper.readTree(persistedMission).get("endedAt").asText());

		assertTrue(
				Duration.between(endedAt, persistedEndedAt).abs().compareTo(Duration.ofNanos(1_000)) <= 0,
				"Persisted endedAt should match the cancellation response within H2's microsecond precision");
	}

	private static MissionRequest missionRequest(Long ligneId, String vehiculeId, StatutMission statut) {
		MissionRequest req = new MissionRequest();
		req.setVehiculeId(vehiculeId);
		req.setLigneId(ligneId);
		req.setStatut(statut);
		return req;
	}
}
