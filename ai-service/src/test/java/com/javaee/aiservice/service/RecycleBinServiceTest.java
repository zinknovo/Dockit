package com.javaee.aiservice.service;

import com.javaee.aiservice.security.BucketPermissionService;
import com.javaee.aiservice.support.JsonRedisFake;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RecycleBinServiceTest {

    @Test
    void restoresWhatItMovedToTheRecycleBin() throws Exception {
        MinIOService minIO = mock(MinIOService.class);
        when(minIO.downloadFile(anyString(), anyString()))
                .thenAnswer(invocation -> new ByteArrayInputStream("hello".getBytes()));
        RecycleBinService recycleBin = new RecycleBinService(minIO, new JsonRedisFake().template(),
                mock(BucketPermissionService.class));
        ReflectionTestUtils.setField(recycleBin, "recycleExpiryDays", 7);

        String recycleId = recycleBin.moveToRecycleBin("user-9", "a.txt", "9");

        assertThat(recycleBin.restoreFromRecycleBin(recycleId, null, "9")).isEqualTo("a.txt");
        verify(minIO).uploadBytes(any(), eq("user-9"), eq("a.txt"), anyString());
    }
}
