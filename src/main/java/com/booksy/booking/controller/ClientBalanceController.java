package com.booksy.booking.controller;

import java.math.BigDecimal;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.ClientBalanceService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** FG-W6-07: a client's unpaid balance from till sales, and settling it. */
@RestController
@RequestMapping("/api/clients")
public class ClientBalanceController {

    private final ClientBalanceService balances;

    public ClientBalanceController(ClientBalanceService balances) {
        this.balances = balances;
    }

    @GetMapping("/{id}/balance")
    public Map<String, Object> get(@PathVariable @IdOf(PublicIdKind.CLIENT) long id) {
        return balances.summary(id);
    }

    @PostMapping("/{id}/balance/settle")
    public Map<String, Object> settle(@PathVariable @IdOf(PublicIdKind.CLIENT) long id,
                                      @RequestBody SettleRequest body) {
        return balances.settle(id, body.amount(), body.method(), body.note());
    }

    public record SettleRequest(BigDecimal amount, String method, String note) {}
}
