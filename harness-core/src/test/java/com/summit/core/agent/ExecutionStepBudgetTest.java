package com.summit.core.agent;

import com.summit.core.conversation.message.UserMessageEntity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExecutionStepBudgetTest {

    private static ContextSpec context() {
        return ContextSpec.builder().context(List.of(UserMessageEntity.from("task"))).build();
    }

    @Test
    void creationCopiesTheDeclaredBudgetIntoTheSnapshot() {
        AgentRequest declared = AgentRequest.builder().contextSpec(context()).maxSteps(7).build();
        AgentRequest unstated = AgentRequest.builder().contextSpec(context()).build();

        assertEquals(7, Execution.create(declared, "agent").getMaxSteps());
        assertEquals(AgentRequest.DEFAULT_MAX_STEPS,
                Execution.create(unstated, "agent").effectiveMaxSteps());
    }

    @Test
    void checkpointWithoutABudgetFallsBackToItsRequest() {
        Execution legacy = Execution.builder()
                .agentRequest(AgentRequest.builder().contextSpec(context()).maxSteps(900).build()).build();

        assertEquals(0, legacy.getMaxSteps());
        assertEquals(900, legacy.effectiveMaxSteps());
        assertEquals(AgentRequest.DEFAULT_MAX_STEPS, Execution.builder()
                .agentRequest(AgentRequest.builder().contextSpec(context()).build()).build().effectiveMaxSteps());
    }
}
