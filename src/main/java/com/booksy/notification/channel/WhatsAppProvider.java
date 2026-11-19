package com.booksy.notification.channel;

import java.util.List;

/** One way of sending a WhatsApp template message (Cloud API shaped: template name, language, body parameters). */
public interface WhatsAppProvider {
    /** Matches platform_settings whatsapp.provider. */
    String id();

    boolean configured();

    Delivery send(String toDigits, String templateName, String lang, List<String> params);
}
