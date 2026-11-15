package com.booksy.support.dto;

import java.util.List;
import java.util.Map;

/** The inbox: the filtered rows plus the per-status counts across the whole queue. */
public record AdminTicketList(List<AdminTicketView> tickets, Map<String, Long> counts) {
}
