package com.booksy.booking.service;

import com.booksy.catalog.dto.ServiceDto;
import com.booksy.catalog.service.ServiceCatalogService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class ServiceCatalogClientTest {

    @Test
    public void getServiceInfo_returns_mapped_info_from_catalog_service() {
        ServiceCatalogService mockSvc = mock(ServiceCatalogService.class);
        ServiceDto dto = new ServiceDto(
                123L,
                10L,
                1L,
                "Cat",
                "Haircut",
                "Nice haircut",
                45,
                null,
                "standard",
                true,
                true,
                "#fff",
                "FIXED",
                java.util.List.of(),
                false,
                false,
                15,
                0,
                5,
                0,
                0
        );
        when(mockSvc.getServiceById(123L)).thenReturn(dto);

        ServiceCatalogClient client = new ServiceCatalogClient(mockSvc);
        ServiceCatalogClient.ServiceInfo info = client.getServiceInfo(123).block();

        assertNotNull(info);
        assertEquals(123, info.getId());
        assertEquals("Haircut", info.getName());
        assertEquals(45, info.getDurationMinutes());
        assertEquals(15, info.getPaddingBefore());
    }
}
