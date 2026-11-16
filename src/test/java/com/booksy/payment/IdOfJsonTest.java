package com.booksy.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.databind.InjectableValues;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.HandlerInstantiator;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import com.booksy.payment.dto.CommissionPaymentRequest;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

class IdOfJsonTest {

    private final PublicIds ids = mock(PublicIds.class);
    private final ObjectMapper mapper = JsonMapper.builder().findAndAddModules()
            .handlerInstantiator(new HandlerInstantiator() {
                @Override
                public com.fasterxml.jackson.databind.JsonDeserializer<?> deserializerInstance(
                        com.fasterxml.jackson.databind.DeserializationConfig c,
                        com.fasterxml.jackson.databind.introspect.Annotated a, Class<?> cls) {
                    return cls == IdOfJson.class ? new IdOfJson(ids) : null;
                }

                @Override
                public com.fasterxml.jackson.databind.KeyDeserializer keyDeserializerInstance(
                        com.fasterxml.jackson.databind.DeserializationConfig c,
                        com.fasterxml.jackson.databind.introspect.Annotated a, Class<?> cls) {
                    return null;
                }

                @Override
                public com.fasterxml.jackson.databind.JsonSerializer<?> serializerInstance(
                        com.fasterxml.jackson.databind.SerializationConfig c,
                        com.fasterxml.jackson.databind.introspect.Annotated a, Class<?> cls) {
                    return null;
                }

                @Override
                public com.fasterxml.jackson.databind.jsontype.TypeResolverBuilder<?> typeResolverBuilderInstance(
                        com.fasterxml.jackson.databind.cfg.MapperConfig<?> c,
                        com.fasterxml.jackson.databind.introspect.Annotated a, Class<?> cls) {
                    return null;
                }

                @Override
                public com.fasterxml.jackson.databind.jsontype.TypeIdResolver typeIdResolverInstance(
                        com.fasterxml.jackson.databind.cfg.MapperConfig<?> c,
                        com.fasterxml.jackson.databind.introspect.Annotated a, Class<?> cls) {
                    return null;
                }
            })
            .injectableValues(new InjectableValues.Std()).build();

    @Test
    void bodyIdsTakeNumberOrUuid() throws Exception {
        UUID staff = UUID.randomUUID(), commission = UUID.randomUUID();
        when(ids.find(eq(PublicIdKind.STAFF), eq(staff))).thenReturn(Optional.of(5L));
        when(ids.find(eq(PublicIdKind.COMMISSION), eq(commission))).thenReturn(Optional.of(77L));
        CommissionPaymentRequest r = mapper.readValue("{\"businessId\":3,\"staffId\":\"" + staff
                + "\",\"amount\":10,\"commissionIds\":[\"" + commission + "\",8]}", CommissionPaymentRequest.class);
        assertThat(r.businessId()).isEqualTo(3L);
        assertThat(r.staffId()).isEqualTo(5L);
        assertThat(r.commissionIds()).containsExactly(77L, 8L);
    }

    @Test
    void garbageAndUnknownUuidFailBinding() {
        when(ids.find(any(), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> mapper.readValue("{\"businessId\":\"0x2A\",\"staffId\":1,\"amount\":1}",
                CommissionPaymentRequest.class)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> mapper.readValue("{\"businessId\":1,\"staffId\":\"" + UUID.randomUUID()
                + "\",\"amount\":1}", CommissionPaymentRequest.class)).isInstanceOf(Exception.class);
    }
}
