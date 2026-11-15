package com.booksy.support.dto;

import java.util.List;

public record AdminTicketThread(AdminTicketView ticket, List<MessageView> messages) {
}
