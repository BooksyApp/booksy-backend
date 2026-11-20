package com.booksy.staff.rent;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.staff.rent.ChairRentService.Ledger;
import com.booksy.staff.rent.ChairRentService.PaymentRequest;
import com.booksy.staff.rent.ChairRentService.RentalRequest;

/** FG-W5-02: a renter's chair rent and its ledger. Lives under the business tenant path. */
@RestController
@RequestMapping("/api/staff/business/{businessId}/{staffId}/chair-rent")
@RequiredArgsConstructor
public class ChairRentController {

    private final ChairRentService rent;

    @GetMapping
    public Ledger get(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId) {
        return rent.get(businessId, staffId);
    }

    @PutMapping
    public Ledger save(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
                       @RequestBody RentalRequest body) {
        return rent.save(businessId, staffId, body);
    }

    @PostMapping("/payments")
    @ResponseStatus(HttpStatus.CREATED)
    public Ledger markPaid(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
                           @RequestBody PaymentRequest body) {
        return rent.markPaid(businessId, staffId, body);
    }
}
