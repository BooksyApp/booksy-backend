package com.booksy.platform.ids.web;

import java.beans.PropertyEditorSupport;

import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.InitBinder;

import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIds;

/**
 * UUID migration, phase 1 (dual input): every {@code @PathVariable}/{@code @RequestParam}
 * named {@code businessId} accepts either the legacy numeric id or the salon's public UUID,
 * without touching the ~205 controller signatures. The value the controller receives is
 * always the internal id. Anything else — including the {@code 0x2A}/{@code #2A} forms
 * Spring's own Long conversion accepts — is a 400; an unknown UUID is a 404.
 *
 * Authorization is NOT done here: TenantAuthorizationFilter resolves the same UUID and
 * checks ownership before the request reaches a controller.
 */
@ControllerAdvice
public class BusinessIdBinderAdvice {

    private final PublicIds publicIds;

    public BusinessIdBinderAdvice(PublicIds publicIds) {
        this.publicIds = publicIds;
    }

    @InitBinder("businessId")
    public void businessId(WebDataBinder binder) {
        binder.registerCustomEditor(Long.class, new BusinessIdEditor(publicIds, true, false));
        binder.registerCustomEditor(long.class, new BusinessIdEditor(publicIds, false, false));
        // Some controllers (analytics, sales, clients, bookings) still type it as int.
        binder.registerCustomEditor(Integer.class, new BusinessIdEditor(publicIds, true, true));
        binder.registerCustomEditor(int.class, new BusinessIdEditor(publicIds, false, true));
    }

    static final class BusinessIdEditor extends PropertyEditorSupport {
        private final PublicIds publicIds;
        private final boolean nullable;
        private final boolean asInt;

        BusinessIdEditor(PublicIds publicIds, boolean nullable, boolean asInt) {
            this.publicIds = publicIds;
            this.nullable = nullable;
            this.asInt = asInt;
        }

        @Override
        public void setAsText(String text) {
            String t = text == null ? "" : text.trim();
            if (t.isEmpty()) {
                if (!nullable) throw new IllegalArgumentException("businessId is required");
                setValue(null);
                return;
            }
            IdRef ref = IdRef.parse(t);
            if (ref == null) throw new IllegalArgumentException("Not a business id");
            long id = ref.isUuid() ? publicIds.resolveBusiness(ref.uuid()) : ref.numeric();
            setValue(asInt ? (Object) Math.toIntExact(id) : (Object) id);
        }
    }
}
