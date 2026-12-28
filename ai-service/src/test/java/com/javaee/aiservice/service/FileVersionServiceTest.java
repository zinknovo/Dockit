package com.javaee.aiservice.service;

import com.javaee.aiservice.dto.FileVersionDTO;
import com.javaee.aiservice.security.BucketPermissionService;
import com.javaee.aiservice.security.RequestUserContext;
import com.javaee.aiservice.support.JsonRedisFake;
import com.javaee.aiservice.vo.FileVersionVO;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FileVersionServiceTest {

    @Test
    void listsEveryVersionItCreatedNewestFirst() throws Exception {
        MinIOService minIO = mock(MinIOService.class);
        when(minIO.downloadFile(anyString(), anyString()))
                .thenAnswer(invocation -> new ByteArrayInputStream("hello".getBytes()));
        FileVersionService versions = new FileVersionService(minIO, new JsonRedisFake().template(),
                mock(BucketPermissionService.class), mock(RequestUserContext.class));

        String first = versions.createVersion("user-9", "a.txt", "9", 5L, "v1");
        String second = versions.createVersion("user-9", "a.txt", "9", 5L, "v2");

        FileVersionDTO query = new FileVersionDTO();
        query.setBucketName("user-9");
        query.setObjectName("a.txt");
        FileVersionVO listed = versions.getVersions(query);
        assertThat(listed.getVersions()).extracting(FileVersionVO.VersionInfo::getVersionId)
                .containsExactly(second, first);
        assertThat(listed.getCurrentVersionId()).isEqualTo(second);
    }
}
