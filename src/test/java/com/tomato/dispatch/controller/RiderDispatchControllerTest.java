package com.tomato.dispatch.controller;

import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.jwt.JwtService;
import com.tomato.common.exception.ApiException;
import com.tomato.dispatch.dto.AcceptOfferResponse;
import com.tomato.dispatch.dto.RiderOfferItemResponse;
import com.tomato.dispatch.dto.RiderOffersResponse;
import com.tomato.dispatch.service.DispatchService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RiderDispatchControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private DispatchService dispatchService;

    @Test
    void listsOffersWithExactContractOfferIdAndOrderIdKeys() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String token = jwtService.generateToken(userId, Role.RIDER);

        when(dispatchService.listRiderOffers(new JwtPrincipal(userId, Role.RIDER), riderId))
                .thenReturn(new RiderOffersResponse(List.of(
                        new RiderOfferItemResponse(offerId.toString(), orderId.toString()))));

        mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers[0].offer_id").value(offerId.toString()))
                .andExpect(jsonPath("$.offers[0].order_id").value(orderId.toString()));
    }

    @Test
    void acceptsOfferAndMapsExpiredOrConflictTo409() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String token = jwtService.generateToken(userId, Role.RIDER);
        JwtPrincipal principal = new JwtPrincipal(userId, Role.RIDER);

        when(dispatchService.acceptOffer(principal, riderId, offerId))
                .thenReturn(new AcceptOfferResponse(
                        offerId.toString(), orderId.toString(), riderId.toString(), "ACCEPTED"));

        mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offer_id").value(offerId.toString()))
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.rider_id").value(riderId.toString()))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));

        when(dispatchService.acceptOffer(principal, riderId, offerId))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "Offer has expired"));

        mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }
}
