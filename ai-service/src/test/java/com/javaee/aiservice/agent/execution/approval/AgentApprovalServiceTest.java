package com.javaee.aiservice.agent.execution.approval;

import com.javaee.aiservice.agent.execution.approval.AgentApprovalService.ApprovalChallenge;
import com.javaee.aiservice.agent.execution.approval.AgentApprovalService.ApprovalResult;
import com.javaee.aiservice.support.JsonRedisFake;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AgentApprovalServiceTest {

    private AgentApprovalService approvals;

    @BeforeEach
    void setUp() {
        approvals = new AgentApprovalService(new JsonRedisFake().template());
        ReflectionTestUtils.setField(approvals, "approvalExpirySeconds", 60L);
    }

    @Test
    void aTokenWorksOnlyOnce() {
        ApprovalChallenge challenge = approvals.createChallenge("u", "file-delete", Map.of("objectName", "a"));

        assertThat(approvals.verifyAndConsumeDetailed(challenge.token(), "u", "file-delete", Map.of("objectName", "a")))
                .isEqualTo(ApprovalResult.OK);
        assertThat(approvals.verifyAndConsumeDetailed(challenge.token(), "u", "file-delete", Map.of("objectName", "a")))
                .isEqualTo(ApprovalResult.EXPIRED_OR_USED);
    }

    @Test
    void anApprovalOnlyCoversTheDocumentItWasGivenFor() {
        ApprovalChallenge challenge = approvals.createChallenge("u", "file-delete", Map.of("documentId", "doc-1"));

        assertThat(approvals.verifyAndConsumeDetailed(challenge.token(), "u", "file-delete", Map.of("documentId", "doc-2")))
                .isEqualTo(ApprovalResult.PARAMS_MISMATCH);
    }

    @Test
    void anAttemptWithOtherParametersBurnsTheToken() {
        ApprovalChallenge challenge = approvals.createChallenge("u", "file-delete", Map.of("objectName", "a"));

        assertThat(approvals.verifyAndConsumeDetailed(challenge.token(), "u", "file-delete", Map.of("objectName", "b")))
                .isEqualTo(ApprovalResult.PARAMS_MISMATCH);
        assertThat(approvals.verifyAndConsumeDetailed(challenge.token(), "u", "file-delete", Map.of("objectName", "a")))
                .isEqualTo(ApprovalResult.EXPIRED_OR_USED);
    }
}
