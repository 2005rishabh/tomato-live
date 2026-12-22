package com.tomato.actor.dto;

import java.util.List;

public record EvalActorsResponse(
        List<EvalRider> riders,
        List<EvalActor> restaurants,
        List<EvalActor> customers
) {
    public record EvalRider(String id, String token, int capacity) {
    }

    public record EvalActor(String id, String token) {
    }
}
