package com.booksy.support.dto;

/** Any field left null is left alone; an empty {@code assignee} clears it. */
public record AdminUpdateRequest(String status, String priority, String assignee) {
}
