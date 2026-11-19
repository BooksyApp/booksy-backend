package com.booksy.platform.payments.billing;

/** A failure of the payment provider, already stripped of provider-specific types. */
public class BillingProviderException extends RuntimeException {

    private final boolean signature;

    public BillingProviderException(String message) {
        this(message, null, false);
    }

    public BillingProviderException(String message, Throwable cause) {
        this(message, cause, false);
    }

    private BillingProviderException(String message, Throwable cause, boolean signature) {
        super(message, cause);
        this.signature = signature;
    }

    public static BillingProviderException badSignature(String message) {
        return new BillingProviderException(message, null, true);
    }

    /** True when the failure is a webhook signature / missing secret problem. */
    public boolean isSignatureProblem() {
        return signature;
    }
}
