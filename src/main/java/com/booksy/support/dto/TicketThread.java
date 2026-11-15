package com.booksy.support.dto;

import java.util.List;

public record TicketThread(TicketView ticket, List<MessageView> messages) {
}
