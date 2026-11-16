package com.booksy.platform.ids.api;

import java.util.UUID;

/**
 * A public id that does not exist, or exists in another salon. Both map to the same 404 so a
 * caller cannot tell "not yours" from "not there" (no cross-tenant enumeration).
 */
public class PublicIdNotFoundException extends RuntimeException {

    private final PublicIdKind kind;

    public PublicIdNotFoundException(PublicIdKind kind, UUID publicId) {
        super(kind + " " + publicId + " not found");
        this.kind = kind;
    }

    public PublicIdKind kind() {
        return kind;
    }
}
