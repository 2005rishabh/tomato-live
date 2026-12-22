package com.tomato.actor.controller;

import com.tomato.actor.dto.EvalActorsRequest;
import com.tomato.actor.dto.EvalActorsResponse;
import com.tomato.actor.dto.EvalActorsResponse.EvalActor;
import com.tomato.actor.dto.EvalActorsResponse.EvalRider;
import com.tomato.actor.service.EvalActorsService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "app.eval.enabled=true")
class EvalActorsEnabledTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EvalActorsService evalActorsService;

    @Test
    void evalActorsEndpointIsEnabledWhenFlagIsTrue() throws Exception {
        EvalActorsResponse response = new EvalActorsResponse(
                List.of(new EvalRider("RIDER-1", "rider-jwt", 2)),
                List.of(new EvalActor("REST-1", "rest-jwt")),
                List.of(new EvalActor("CUSTOMER-1", "customer-jwt"))
        );
        when(evalActorsService.createActors(any(EvalActorsRequest.class))).thenReturn(response);

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "riders": 1,
                                  "restaurants": 1,
                                  "customers": 1,
                                  "near": { "lat": 28.4595, "lng": 77.0266 },
                                  "rider_capacity": 2
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders[0].id").value("RIDER-1"))
                .andExpect(jsonPath("$.riders[0].token").value("rider-jwt"))
                .andExpect(jsonPath("$.riders[0].capacity").value(2))
                .andExpect(jsonPath("$.restaurants[0].id").value("REST-1"))
                .andExpect(jsonPath("$.restaurants[0].token").value("rest-jwt"))
                .andExpect(jsonPath("$.customers[0].id").value("CUSTOMER-1"))
                .andExpect(jsonPath("$.customers[0].token").value("customer-jwt"));
    }
}
