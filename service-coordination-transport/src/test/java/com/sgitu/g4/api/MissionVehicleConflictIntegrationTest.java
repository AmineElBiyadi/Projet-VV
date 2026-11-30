package com.sgitu.g4.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgitu.g4.dto.LigneRequest;
import com.sgitu.g4.dto.MissionRequest;
import com.sgitu.g4.entity.StatutMission;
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

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void logs_estPublic() throws Exception {
		mockMvc.perform(get("/api/g4/logs"))
				.andExpect(status().isOk());
	}

	@Test
	@WithMockUser(username = "admin.technique", roles = { "G4_OPERATOR", "DISPATCHER" })
	void deuxMissionsEnCoursMemeVehicule_retourne409() throws Exception {
		LigneRequest ligne = new LigneRequest();
		ligne.setCode("MIS-L1");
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
		ligne.setCode("LIFE-PLAN-1");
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
				ligneId, "00000000-0000-4000-8000-000000000002", StatutMission.PLANIFIEE);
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
		ligne.setCode("LIFE-CLOSE-1");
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
				ligneId, "00000000-0000-4000-8000-000000000003", StatutMission.EN_COURS);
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
	}

	private static MissionRequest missionRequest(Long ligneId, String vehiculeId, StatutMission statut) {
		MissionRequest req = new MissionRequest();
		req.setVehiculeId(vehiculeId);
		req.setLigneId(ligneId);
		req.setStatut(statut);
		return req;
	}
}
