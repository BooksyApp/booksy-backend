package com.booksy.business.records;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.storage.ImageStorage;
import com.booksy.platform.storage.PrivateUploads;

/** W1-09: a deleted client photo leaves the disk too; another salon's photo cannot be claimed. */
class ClientPhotoPrivacyTest {

    private static final UUID U = UUID.fromString("3f1c2a7e-9b4d-4c11-8e2f-5a6b7c8d9e01");
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ImageStorage storage = mock(ImageStorage.class);
    private final ClientRecordService svc = new ClientRecordService(jdbc, storage, new PrivateUploads("k"));

    @Test
    void deletingThePhotoDeletesTheFile() {
        when(jdbc.queryForList(anyString(), eq(String.class), any(), any())).thenReturn(List.of(ImageStorage.urlOf(U)));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any())).thenReturn(0);
        svc.deletePhoto(1L, 9L);
        verify(storage).delete(U);
    }

    @Test
    void aPhotoStillUsedByAnotherRowStays() {
        when(jdbc.queryForList(anyString(), eq(String.class), any(), any())).thenReturn(List.of(ImageStorage.urlOf(U)));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any())).thenReturn(1);
        svc.deletePhoto(1L, 9L);
        verify(storage, never()).delete(any());
    }

    @Test
    void anotherSalonsPhotoCannotBeClaimed() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any())).thenReturn(1);
        assertThatThrownBy(() -> svc.addPhoto(1L, 2L, ImageStorage.urlOf(U), "AFTER", null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("another salon");
    }
}
