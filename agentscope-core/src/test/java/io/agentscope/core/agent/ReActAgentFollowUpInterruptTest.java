/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.core.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.interruption.InterruptSource;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.tool.Toolkit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

/** 消息接续只保存业务上下文，旧命令终态不能成为下一次模型的助手回答。 */
class ReActAgentFollowUpInterruptTest {
    private static final String STOP_TEXT = "我注意到你刚刚中断了当前操作。接下来需要我做什么？";

    @Test
    void followUpDropsUnfinishedModelTextButRetainsPendingTools() {
        var agentRef = new java.util.concurrent.atomic.AtomicReference<ReActAgent>();
        var context = RuntimeContext.builder().userId("partial-user").sessionId("partial").build();
        var requests = new ArrayList<List<Msg>>();
        var model =
                new ChatModelBase() {
                    @Override
                    public String getModelName() {
                        return "partial-weather";
                    }

                    @Override
                    protected Flux<ChatResponse> doStream(
                            List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
                        requests.add(List.copyOf(messages));
                        if (requests.size() > 1) {
                            return Flux.just(
                                    ChatResponse.builder()
                                            .content(
                                                    List.of(
                                                            TextBlock.builder()
                                                                    .text("深圳大后天多云，气温20～25℃。")
                                                                    .build()))
                                            .build());
                        }
                        return Flux.concat(
                                Flux.just(
                                        ChatResponse.builder()
                                                .content(
                                                        List.of(
                                                                TextBlock.builder()
                                                                        .text("明天深圳是")
                                                                        .build(),
                                                                ThinkingBlock.builder()
                                                                        .thinking("我需要")
                                                                        .build(),
                                                                ToolUseBlock.builder()
                                                                        .id("partial-weather")
                                                                        .name("weather")
                                                                        .input(Map.of())
                                                                        .build()))
                                                .build()),
                                Flux.defer(
                                        () -> {
                                            agentRef.get()
                                                    .interrupt(
                                                            "partial-user",
                                                            "partial",
                                                            InterruptSource.FOLLOW_UP,
                                                            null);
                                            return Flux.just(
                                                    ChatResponse.builder()
                                                            .content(
                                                                    List.of(
                                                                            TextBlock.builder()
                                                                                    .text("晴天")
                                                                                    .build()))
                                                            .build());
                                        }));
                    }
                };
        var agent = ReActAgent.builder().name("asst").model(model).toolkit(new Toolkit()).build();
        agentRef.set(agent);
        Msg interrupted = agent.call(List.of(new UserMessage("帮我查一下明天的天气。")), context).block();
        assertEquals(GenerateReason.INTERRUPTED, interrupted.getGenerateReason());
        var saved = agent.getAgentState(context).getContext();
        assertTrue(
                saved.stream().noneMatch(m -> m.getTextContent().contains("明天深圳是")),
                "未完成正文不能污染接续上下文");
        assertTrue(
                saved.stream()
                        .flatMap(m -> m.getContentBlocks(ThinkingBlock.class).stream())
                        .findAny()
                        .isEmpty());
        assertEquals(
                1,
                saved.stream()
                        .flatMap(m -> m.getContentBlocks(ToolUseBlock.class).stream())
                        .count());
        assertEquals(
                1,
                saved.stream()
                        .flatMap(m -> m.getContentBlocks(ToolResultBlock.class).stream())
                        .count());
        Msg last = agent.call(List.of(new UserMessage("深圳大后天的天气。")), context).block();
        assertEquals("深圳大后天多云，气温20～25℃。", last.getTextContent());
        assertTrue(requests.get(1).stream().noneMatch(m -> m.getTextContent().contains("明天深圳是")));
    }

    @Test
    void consecutiveFollowUpsPersistToolsAndInputsWithoutRecoverySpeech() {
        var requests = new ArrayList<List<Msg>>();
        var model =
                new ChatModelBase() {
                    private int calls;

                    @Override
                    public String getModelName() {
                        return "weather-regression";
                    }

                    @Override
                    protected Flux<ChatResponse> doStream(
                            List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
                        requests.add(List.copyOf(messages));
                        calls++;
                        if (calls <= 2) {
                            return Flux.just(
                                    ChatResponse.builder()
                                            .content(
                                                    List.of(
                                                            ToolUseBlock.builder()
                                                                    .id("weather-" + calls)
                                                                    .name("weather")
                                                                    .input(Map.of())
                                                                    .build()))
                                            .build());
                        }
                        return Flux.just(
                                ChatResponse.builder()
                                        .content(
                                                List.of(
                                                        TextBlock.builder()
                                                                .text("深圳大后天多云，气温20～25℃。")
                                                                .build()))
                                        .build());
                    }
                };
        AtomicInteger interrupts = new AtomicInteger();
        MiddlewareBase followUp =
                new MiddlewareBase() {
                    @Override
                    public Flux<AgentEvent> onModelCall(
                            Agent agent,
                            RuntimeContext ctx,
                            ModelCallInput input,
                            Function<ModelCallInput, Flux<AgentEvent>> next) {
                        return next.apply(input)
                                .doOnNext(
                                        event -> {
                                            if (event instanceof ModelCallEndEvent
                                                    && interrupts.getAndIncrement() < 2) {
                                                ((ReActAgent) agent)
                                                        .interrupt(
                                                                ctx.getUserId(),
                                                                ctx.getSessionId(),
                                                                InterruptSource.FOLLOW_UP,
                                                                null);
                                            }
                                        });
                    }
                };
        var store = new InMemoryAgentStateStore();
        var context =
                RuntimeContext.builder().userId("follow-up-user").sessionId("weather").build();
        var agent =
                ReActAgent.builder()
                        .name("asst")
                        .model(model)
                        .toolkit(new Toolkit())
                        .stateStore(store)
                        .middlewares(List.of(followUp))
                        .build();

        for (String input : List.of("帮我查一下明天的天气。", "深圳的后天的天气。")) {
            Msg result = agent.call(List.of(new UserMessage(input)), context).block();
            assertNotNull(result);
            assertEquals(GenerateReason.INTERRUPTED, result.getGenerateReason());
            assertTrue(result.getTextContent().isBlank(), "接续中断不生成用户停止话术");
            var saved =
                    store.get("follow-up-user", "weather", "agent_state", AgentState.class)
                            .orElseThrow();
            assertTrue(
                    saved.getContext().stream()
                            .noneMatch(m -> m.getGenerateReason() == GenerateReason.INTERRUPTED),
                    "接续终态不进入模型历史");
            assertTrue(
                    saved.getContext().stream()
                            .noneMatch(m -> m.getTextContent().contains(STOP_TEXT)));
        }

        Msg last = agent.call(List.of(new UserMessage("大后天的天气。")), context).block();
        assertNotNull(last);
        assertEquals(GenerateReason.MODEL_STOP, last.getGenerateReason());
        assertEquals("深圳大后天多云，气温20～25℃。", last.getTextContent());
        List<Msg> finalInput = requests.get(2);
        assertEquals(
                List.of("帮我查一下明天的天气。", "深圳的后天的天气。", "大后天的天气。"),
                finalInput.stream()
                        .filter(m -> m.getRole() == MsgRole.USER)
                        .map(Msg::getTextContent)
                        .toList());
        assertTrue(finalInput.stream().noneMatch(m -> m.getTextContent().contains(STOP_TEXT)));
        var uses =
                finalInput.stream()
                        .flatMap(m -> m.getContentBlocks(ToolUseBlock.class).stream())
                        .toList();
        var results =
                finalInput.stream()
                        .flatMap(m -> m.getContentBlocks(ToolResultBlock.class).stream())
                        .toList();
        assertEquals(2, uses.size());
        assertEquals(
                uses.stream().map(ToolUseBlock::getId).toList(),
                results.stream().map(ToolResultBlock::getId).toList(),
                "中断前未执行的工具必须补齐结果");
    }

    @Test
    void explicitStopKeepsItsRecoveryResult() {
        var agentRef = new java.util.concurrent.atomic.AtomicReference<ReActAgent>();
        var context = RuntimeContext.builder().userId("manual-user").sessionId("manual").build();
        var model =
                new ChatModelBase() {
                    @Override
                    public String getModelName() {
                        return "manual-stop";
                    }

                    @Override
                    protected Flux<ChatResponse> doStream(
                            List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
                        agentRef.get().interrupt("manual-user", "manual");
                        return Flux.error(new InterruptedException("用户停止"));
                    }
                };
        var agent = ReActAgent.builder().name("asst").model(model).toolkit(new Toolkit()).build();
        agentRef.set(agent);
        Msg result = agent.call(List.of(new UserMessage("查天气")), context).block();
        assertNotNull(result);
        assertEquals(GenerateReason.INTERRUPTED, result.getGenerateReason());
        assertEquals(STOP_TEXT, result.getTextContent());
    }
}
