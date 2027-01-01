package es.jvbabi.overmail.server.ai.chat

import ai.koog.agents.core.agent.GraphAIAgent
import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.agent.session.AIAgentLLMWriteSession
import ai.koog.agents.core.dsl.builder.node
import ai.koog.agents.core.dsl.builder.strategy
import ai.koog.agents.core.dsl.extension.ReceivedToolResults
import ai.koog.agents.core.environment.ReceivedToolResult
import ai.koog.agents.core.environment.ToolResultKind
import ai.koog.serialization.kotlinx.toKotlinxJsonObject
import ai.koog.agents.core.dsl.extension.nodeExecuteTools
import ai.koog.agents.core.dsl.extension.onTextMessage
import ai.koog.agents.core.dsl.extension.onToolCalls
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.prompt.Prompt
import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.streaming.StreamFrame
import ai.koog.prompt.streaming.toMessageResponse
import ai.koog.prompt.executor.clients.LLMClient
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.llm.LLModel
import es.jvbabi.overmail.server.ai.chat.tools.CreateLabelTool
import es.jvbabi.overmail.server.ai.chat.tools.DeleteKnowledgeTool
import es.jvbabi.overmail.server.ai.chat.tools.ReadKnowledgeTool
import es.jvbabi.overmail.server.ai.chat.tools.SearchKnowledgeTool
import es.jvbabi.overmail.server.ai.chat.tools.WriteKnowledgeTool
import es.jvbabi.overmail.server.ai.chat.tools.LabelEmailTool
import es.jvbabi.overmail.server.ai.chat.tools.ReadEmailTool
import es.jvbabi.overmail.server.ai.chat.tools.RenameChatTool
import es.jvbabi.overmail.server.ai.chat.tools.SearchEmailsTool
import es.jvbabi.overmail.server.ai.chat.tools.UnlabelEmailTool
import es.jvbabi.overmail.server.config.ApplicationConfig
import es.jvbabi.overmail.server.data.notifier.AiChatMessageStream
import es.jvbabi.overmail.server.data.notifier.AiChatNotifier
import es.jvbabi.overmail.server.data.notifier.AiChatStreamNotifier
import es.jvbabi.overmail.server.data.knowledge.KnowledgeStore
import es.jvbabi.overmail.server.data.notifier.MailNotifier
import es.jvbabi.overmail.server.database.OvermailDatabase
import es.jvbabi.overmail.server.database.models.AiChat
import es.jvbabi.overmail.server.database.models.AiChatMessage
import es.jvbabi.overmail.server.database.models.AiChatMessages
import es.jvbabi.overmail.server.database.models.User
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import kotlin.time.Clock

private val logger = KotlinLogging.logger {}

/** Beyond this the run is a loop, not an answer. Only reachable once the graph calls tools. */
private const val MAX_AGENT_ITERATIONS = 25

/**
 * Answers one chat message.
 *
 * The graph is the usual tool loop: ask the model, run whatever tools it called, hand the results
 * back, repeat until it answers in plain text.
 */
class ChatAgent(
    config: ApplicationConfig.AiConfig,
    private val model: LLModel,
    private val database: OvermailDatabase,
    private val streamNotifier: AiChatStreamNotifier,
    private val chatNotifier: AiChatNotifier,
    /** Handed to the tools that write: what they change has to reach the screens showing it. */
    private val mailNotifier: MailNotifier,
    /** What the assistant knows about this user, shared with the classification. */
    private val knowledgeStore: KnowledgeStore,
    /** The provider the model is asked through. A parameter so a test can answer in its place. */
    llmClient: LLMClient = OpenAILLMClient(
        apiKey = config.apiKey,
        settings = OpenAIClientSettings(baseUrl = config.baseUrl),
    ),
) : ChatResponder {

    private val promptExecutor = MultiLLMPromptExecutor(llmClient)

    /**
     * The graph, built per run: its nodes write the answer into [stream] while the model produces
     * it, and that stream belongs to one message.
     */
    private fun strategy(
        stream: AiChatMessageStream,
        recorder: ChatToolCallRecorder,
    ) = strategy<String, String>("overmail-chat") {
        val respond by node<String, Message.Assistant>(ChatAgentGraph.RESPOND) { request ->
            llm.writeSession {
                appendPrompt { user(request) }
                streamAssistantMessage(stream)
            }
        }

        val executeTools by nodeExecuteTools(ChatAgentGraph.EXECUTE_TOOLS)

        val sendToolResults by node<ReceivedToolResults, Message.Assistant>(ChatAgentGraph.SEND_TOOL_RESULTS) { results ->
            // Kept with the message: the next turn of this chat gets the same results back
            // instead of the model calling the tool again for what it already knows.
            results.toolResults.forEach { result -> recorder.record(result) }

            llm.writeSession {
                appendPrompt { user { results.toolResults.forEach { result -> toolResult(result.toMessagePart()) } } }
                streamAssistantMessage(stream)
            }
        }

        edge(nodeStart forwardTo respond)

        // Tool calls before text, and not the other way round: a model that says something on its
        // way to a tool call ("let me look") produces both, and the first matching edge wins --
        // with text first, that answer would end the run before the tool ever ran.
        edge(respond forwardTo executeTools onToolCalls { true })
        edge(respond forwardTo nodeFinish onTextMessage { true })
        edge(executeTools forwardTo sendToolResults)
        edge(sendToolResults forwardTo executeTools onToolCalls { true })
        edge(sendToolResults forwardTo nodeFinish onTextMessage { true })
    }

    /**
     * Runs the agent for the pending message [messageId] and writes the answer onto it.
     *
     * The row exists before this is called (the endpoint creates it, so the client can render the
     * message as pending right away); this only fills it in.
     *
     * Cancelling the coroutine this runs in is how an answer is stopped, see [ChatAgentQueue.stop]:
     * what was written until then is kept and the message is marked as stopped.
     */
    override suspend fun run(messageId: AiChatMessage.Id) {
        // Before anything can go wrong: every exit from here has to end the stream, or a client
        // waits for an answer that nobody is writing. The queue opened it when the message was
        // enqueued, and opening is idempotent.
        val stream = streamNotifier.open(messageId)
        var stopped = false

        try {
            val recorder = ChatToolCallRecorder()

            // Loading the turn sits inside as well: a run stopped this early still has to leave
            // its message finished.
            val turn = try {
                (loadTurn(messageId) ?: return).also { turn -> answer(turn, stream, recorder) }
            } catch (exception: Exception) {
                // A cancellation is only a stop when it is this coroutine that was cancelled; one
                // that surfaces while it is still active came out of the run itself -- a timeout
                // further down, say -- and is a failure like any other.
                stopped = exception is CancellationException && !currentCoroutineContext().isActive

                // Whatever the model managed to write is kept and the message is marked finished:
                // the client stops waiting for an answer that is not coming. The queue logs it.
                // Non-cancellable, because the write suspends and a stopped run is cancelled
                // already -- without it the row would stay pending for good.
                val partial = stream.snapshot()
                withContext(NonCancellable) {
                    finish(
                        messageId,
                        content = partial.content,
                        tokensOutput = partial.tokensOutput,
                        toolCalls = recorder.recorded(),
                        stopped = stopped,
                    )
                }
                throw exception
            }

            val answer = stream.snapshot()
            finish(
                messageId,
                content = answer.content,
                tokensOutput = answer.tokensOutput,
                toolCalls = recorder.recorded(),
            )
            // Only reached by an answer that ran to its end. A stopped one names nothing: the
            // user just asked for the model to stop working, and half an answer is a poor source
            // for a title. The chat stays nameless until its next answer, which names it then.
            nameChat(turn, answer.content)
        } finally {
            // After the row is written, so a client that reloads on `done` sees the same text it
            // was just streamed.
            stream.complete(stopped = stopped)
            streamNotifier.close(messageId)
        }
    }

    override suspend fun finishStopped(messageId: AiChatMessage.Id) =
        finishStoppedAnswer(messageId, database, streamNotifier)

    private suspend fun answer(turn: ChatTurn, stream: AiChatMessageStream, recorder: ChatToolCallRecorder) {
        val agentConfig = AIAgentConfig(
            prompt = chatPrompt(turn),
            model = model,
            maxAgentIterations = MAX_AGENT_ITERATIONS,
        )

        val agent = GraphAIAgent(
            promptExecutor = promptExecutor,
            agentConfig = agentConfig,
            strategy = strategy(stream, recorder),
            // Built per run and bound to the owner of this chat: the tools take no user argument,
            // so there is nothing the model could say to reach another user's data.
            toolRegistry = chatToolRegistry(
                userId = turn.userId,
                chatId = turn.chatId,
                database = database,
                mailNotifier = mailNotifier,
                chatNotifier = chatNotifier,
                knowledgeStore = knowledgeStore,
                stream = stream,
            ),
        )

        // The return value is the last message only; what the client saw -- and what is stored --
        // is everything the run streamed, which includes text written before a tool call.
        try {
            agent.run(turn.request)
        } finally {
            agent.close()
        }
    }

    /**
     * Streams one model turn into [stream] and returns it as a message.
     *
     * Unlike `requestLLM`, a streaming request does not write its answer back into the prompt, so
     * that happens here -- without it the next turn would not see what the model just said.
     */
    private suspend fun AIAgentLLMWriteSession.streamAssistantMessage(
        stream: AiChatMessageStream,
    ): Message.Assistant {
        var firstTextOfTurn = true
        var thinking = false

        /** Closes an open thinking element, so nothing after it lands inside. */
        fun endThinking() {
            if (!thinking) return
            thinking = false
            stream.append(THINKING_END)
        }

        val frames = requestLLMStreaming()
            .onEach { frame ->
                when (frame) {
                    is StreamFrame.ReasoningDelta -> {
                        val text = frame.text ?: return@onEach
                        if (!thinking) {
                            thinking = true
                            if (stream.snapshot().content.isNotBlank()) stream.append("\n\n")
                            stream.append(THINKING_START)
                        }
                        stream.append(escapeThinking(text))
                    }

                    is StreamFrame.TextDelta -> {
                        endThinking()
                        // A turn that follows text of an earlier turn (a remark before a tool
                        // call) would otherwise run into it without a break.
                        if (firstTextOfTurn) {
                            firstTextOfTurn = false
                            if (stream.snapshot().content.isNotBlank()) stream.append("\n\n")
                        }
                        stream.append(frame.text)
                    }

                    // A tool call ends the thinking that led to it; everything else is not text.
                    else -> endThinking()
                }
            }
            .toList()

        endThinking()

        return frames.toMessageResponse().also { response ->
            appendPrompt { message(response) }
            // Reported by the provider in the last frame of the stream; null when it does not
            // send usage at all, and then the answer simply stays at what the other turns cost.
            response.metaInfo.outputTokensCount?.let { tokens -> stream.addOutputTokens(tokens) }
        }
    }

    /**
     * Gives the chat a name once, from its first exchange. Skipped as soon as it has one -- and
     * never for a name the user typed, which is what `nameSetByUser` is there for.
     */
    private suspend fun nameChat(turn: ChatTurn, answer: String) {
        val needsName = database.query {
            AiChat.findById(turn.chatId)?.let { chat -> !chat.nameSetByUser && chat.name == null } == true
        }
        if (!needsName) return

        val name = try {
            promptExecutor.execute(
                prompt = prompt("overmail-chat-name") {
                    system(NAME_PROMPT)
                    user(chatNamingInput(request = turn.question, answer = answer))
                },
                model = model,
            ).textContent()
        } catch (exception: Exception) {
            // A nameless chat is worth far less than a failed answer, so this stays a warning:
            // the answer itself is already written and must not be rolled back over a title.
            logger.warn(exception) { "Naming the chat of message failed" }
            return
        }

        val cleaned = cleanChatName(name) ?: return

        // Read back inside the transaction that writes it: the client is told about the new name
        // right after, and an entity from an earlier transaction cannot be written here.
        val chat = database.query {
            AiChat.findById(turn.chatId)
                ?.takeIf { !it.nameSetByUser && it.name == null }
                ?.also { it.name = cleaned }
        } ?: return

        chatNotifier.notifyChatUpsert(userId = turn.userId, chat = chat)
    }

    /**
     * Everything the run needs, read out of the database in one go: the entities are bound to
     * their transaction, and the model call happens long after it closed.
     */
    private suspend fun loadTurn(messageId: AiChatMessage.Id): ChatTurn? = database.query {
        val message = AiChatMessage.findById(messageId) ?: run {
            logger.warn { "Chat agent run requested for unknown message $messageId" }
            return@query null
        }

        // Everything before the pending message is context; a message written while the model is
        // answering belongs to the next run, not this one.
        val previous = AiChatMessage
            .find { (AiChatMessages.chatId eq message.chat.id) and (AiChatMessages.sentAt less message.sentAt) }
            .orderBy(AiChatMessages.sentAt to SortOrder.ASC)
            .mapNotNull { it.asTurnMessage() }

        // The last user message is what the agent is asked to answer, so it is not part of the
        // prompt history -- the graph's first node appends it.
        val request = previous.lastOrNull() as? ChatTurn.Message.User ?: run {
            logger.warn { "Chat message $messageId has no user message to answer" }
            return@query null
        }

        ChatTurn(
            chatId = message.chat.id.value,
            userId = message.chat.user.id.value,
            history = previous.dropLast(1),
            request = request.text,
            question = request.question,
        )
    }

    private suspend fun finish(
        messageId: AiChatMessage.Id,
        content: String,
        tokensOutput: Int,
        toolCalls: List<AiChatMessage.MessageContent.AgentMessageContent.ToolCall>,
        stopped: Boolean = false,
    ) = database.query {
        val message = AiChatMessage.findById(messageId) ?: return@query
        // The model is written with the answer, not taken from the placeholder row: the config
        // can change between the message being created and it being answered.
        message.content = AiChatMessage.MessageContent.AgentMessageContent(
            text = content,
            model = model.id,
            // Only what the answer cost: naming the chat is a call of its own and not part of
            // what the user asked for.
            tokensOutput = tokensOutput,
            toolCalls = toolCalls,
            stopped = stopped,
        )
        message.finishedAt = Clock.System.now()
    }

    internal companion object {

        /**
         * What the model reasoned before answering, shown next to the tools it used. The text
         * lives inside the element, so it streams like the rest of the answer.
         */
        const val THINKING_START = "<toolcall-thinking>"
        const val THINKING_END = "</toolcall-thinking>"

        /**
         * Reasoning is prose, and it ends up inside an element of the answer: `<` and `&` would
         * otherwise start markup, and a blank line would end the element before its closing tag.
         */
        internal fun escapeThinking(text: String): String = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(Regex("\\n\\s*\\n+"), "\n")

        /**
         * Goes along with a message the search bar sent, see [AiChatMessage.MessageContent.UserMessageContent.Purpose.Search].
         * The user does not see it: what they see is their own search.
         */
        const val SEARCH_INSTRUCTIONS =
            "[Note from the app, not written by the user: the user is looking for one or more " +
                "emails and typed the above into the search bar, which did not settle it. The first " +
                "line is free text describing the email, the lines below it are filters they picked: " +
                "people it is from, to, or from or to, and labels it carries. Of several senders any " +
                "will do; of everything else all have to hold. Search for it right away with " +
                "`${SearchEmailsTool.NAME}`, without asking back first. The search bar already tried " +
                "the words as they are, so go beyond them: search for synonyms, for the same words " +
                "in other languages, for the likely sender, and for a period when the text implies " +
                "one, and drop a filter only when nothing is found with it -- say so if you do. Read " +
                "the promising emails when their metadata does not settle it. Answer with the emails " +
                "that fit, the best one first, each with a few words on why it does, and leave out " +
                "those that do not. Answer in the language of the free text, or of the line labels " +
                "when there is none.]"

        /**
         * Grows with the tools: what the agent can do is the tool registry, and the list of what
         * it cannot do has to be kept next to it -- a model that is not told will happily promise
         * a rule it has no way to create.
         */
        const val SYSTEM_PROMPT =
            "You are Overmail's assistant. You help the user with their mailbox: finding emails " +
                "and understanding what they contain. Answer in the language the user writes in, " +
                "and keep answers short.\n" +
                "The user can attach references to their message; they appear as `[email:<id>]`, " +
                "`[label:<id>]` and `[sender:<id>]`. Read an attached email with the " +
                "`${ReadEmailTool.NAME}` tool before answering questions about it, instead of " +
                "guessing from the id. Every tool only ever sees this user's own data.\n" +
                "Use `${SearchEmailsTool.NAME}` to find emails; it answers with metadata only, so " +
                "read the ones whose content you need. Its `text` looks into what the emails say, " +
                "and an id the user attached goes into the argument for ids, not into a text. Say what you searched for when nothing " +
                "was found, rather than claiming there is no such email.\n" +
                "You keep what you learn about this user: `${SearchKnowledgeTool.NAME}` looks it " +
                "up by keyword and `${ReadKnowledgeTool.NAME}` reads an entry in full. Look " +
                "before you answer anything about how this user works, who writes to them, or a " +
                "date they mentioned before -- it is cheaper than asking them again. Write with " +
                "`${WriteKnowledgeTool.NAME}` sparingly, only for what is significant and will " +
                "still matter in months: a decision or preference of the user, who a " +
                "correspondent is to them, a contract or account they have, a date with real " +
                "consequences. The content of one email is not worth an entry, and neither is " +
                "routine mail such as a login notification, a code, a delivery update or a " +
                "receipt. Do not write down what you were only asked to do once, and never write " +
                "what the user has not told you. Before writing, search for an entry on the same " +
                "topic and extend it -- read it, then write it back under its name with your " +
                "addition -- rather than starting a new one beside it. " +
                "`${DeleteKnowledgeTool.NAME}` removes an entry you wrote yourself once it is " +
                "wrong or no longer holds, or when the user asks you to forget it; the entries " +
                "the user wrote are not yours to delete.\n" +
                "Labels are the user's own vocabulary for their mailbox, and the tools that write " +
                "them change what the user sees right away. Only use them when the user asked for " +
                "it. `${CreateLabelTool.NAME}` makes one -- and answers with the existing label " +
                "when that name is already taken, which is how to turn a name into an id. " +
                "`${LabelEmailTool.NAME}` and `${UnlabelEmailTool.NAME}` attach and detach one " +
                "email at a time. Prefer a label the user already has over a new one, and say " +
                "which labels you changed.\n" +
                "The chat you are in carries a name, and `${RenameChatTool.NAME}` changes it: use " +
                "it when what the chat is about has moved away from its name, or when the user " +
                "asks for a name -- once per answer at most, and never on a name the user wrote " +
                "themselves unless they ask. A chat that has no name yet is named on its own " +
                "when your answer is done, so leave that one be.\n" +
                "When a tool is the next step, call it: do not announce the call or say that " +
                "you are about to make it, and never write a tool call out as text.\n" +
                "When you mention an email, a label or a person in your answer, write it as the " +
                "element `<email id=\"...\"></email>`, `<label id=\"...\"></label>` or " +
                "`<person id=\"...\"></person>` with the id the tool result or the user's " +
                "message gave you. The user never sees the element or the id: it is displayed as " +
                "the email's subject, the label's name or the person's name. Write the sentence " +
                "around it as if that text stood there -- keep the articles and cases right, and " +
                "do not repeat the subject, name or address next to the element. Use an id only " +
                "where it came from; never invent one, and write the plain name when you have " +
                "no id.\n" +
                "Your tools are everything you can do: search the mailbox and read an email, " +
                "look up, write and delete what you know about the user, create a label and put " +
                "it on or take it off an email, and rename this chat. You cannot archive, move, " +
                "delete or send mail, you cannot rename or delete a label, you cannot change the " +
                "user's settings, and you cannot set up anything that acts on future emails. " +
                "When the user asks for something you have no tool for, say in one sentence that " +
                "you cannot do it, and stop there: never promise it, never ask what to set up, " +
                "never say it is done or under way, and do not offer to do it later."
    }
}

/**
 * The conversation as the model sees it: the system prompt, then every earlier turn.
 *
 * An answer that used tools is replayed as the call and its result before the text, each call
 * directly followed by its own result -- that is the shape providers expect, and it is what lets
 * a follow-up question be answered from what was already looked up.
 */
internal fun chatPrompt(turn: ChatTurn): Prompt = prompt("overmail-chat") {
    system(ChatAgent.SYSTEM_PROMPT)

    turn.history.forEach { message ->
        when (message) {
            is ChatTurn.Message.User -> user(message.text)
            is ChatTurn.Message.Agent -> {
                message.toolCalls.forEach { call ->
                    toolCall(MessagePart.Tool.Call(id = call.id, tool = call.tool, args = call.arguments))
                    toolResult(
                        MessagePart.Tool.Result(
                            id = call.id,
                            tool = call.tool,
                            output = call.result,
                            isError = call.isError,
                        )
                    )
                }
                // Blank once the markup is gone for an answer that was nothing but tool calls:
                // an empty assistant message says nothing, and some providers reject it.
                val said = stripReplayMarkup(message.text)
                if (said.isNotBlank()) assistant(said)
            }
        }
    }
}

/**
 * Every element a tool writes into an answer when it runs, opening and closing tag alike. Matched
 * by the prefix rather than by a list of names, so a tool added later is covered without anyone
 * remembering this, as long as it keeps the prefix -- `ChatPromptTest` runs the markup of every tool
 * through it. The attributes are escaped (`escapeAttribute`), so no `>` ends the tag early.
 */
private val TOOL_CALL_TAG = Regex("</?toolcall-[a-zA-Z0-9-]+(?:\\s[^<>]*)?>")

/**
 * A stored answer reduced to what the model said to the user.
 *
 * The stored text is everything that was streamed, because that is what the client renders: the
 * reasoning, and an element for every tool that ran. Replayed unchanged it reads to the model as
 * something it typed itself, right next to its own remarks -- and it imitates that, announcing a
 * call or writing out its markup instead of making it, more so with every turn. The calls are in
 * the history as real tool calls already, so nothing is lost by leaving their rendering out.
 *
 * The elements standing for an email, a label or a person stay: the model is asked to write those.
 */
internal fun stripReplayMarkup(text: String): String = text
    // First, and with its content: `escapeThinking` leaves no `<` inside, so the next closing tag
    // is its own -- and a run that ended mid-thought left no closing tag at all, which takes the
    // rest of the text with it.
    .replace(THINKING_ELEMENT, "")
    .replace(TOOL_CALL_TAG, "")
    // Every element stood in a block of its own, so each one leaves its blank lines behind.
    .replace(Regex("[ \\t]+\\n"), "\n")
    .replace(Regex("\\n{3,}"), "\n\n")
    .trim()

/**
 * Collects what the tools of one run answered, in the order they ran.
 *
 * Synchronized: tools may run in parallel, and the list is read once the run is over.
 */
internal class ChatToolCallRecorder {
    private val calls = mutableListOf<AiChatMessage.MessageContent.AgentMessageContent.ToolCall>()

    @Synchronized
    fun record(result: ReceivedToolResult) {
        calls += AiChatMessage.MessageContent.AgentMessageContent.ToolCall(
            id = result.id,
            tool = result.tool,
            arguments = result.toolArgs.toKotlinxJsonObject().toString(),
            result = result.output,
            isError = result.resultKind !is ToolResultKind.Success,
        )
    }

    @Synchronized
    fun recorded(): List<AiChatMessage.MessageContent.AgentMessageContent.ToolCall> = calls.toList()
}

/**
 * The tools of one run, bound to the user whose chat it is and to the stream its answer goes into:
 * the tools take no user argument, so there is nothing the model could say to reach another user's
 * data, and what they looked at shows up in the answer.
 *
 * Top-level rather than a method, so a test can build the same registry the agent runs with.
 */
internal fun chatToolRegistry(
    userId: User.Id,
    chatId: AiChat.Id,
    database: OvermailDatabase,
    mailNotifier: MailNotifier,
    chatNotifier: AiChatNotifier,
    knowledgeStore: KnowledgeStore,
    stream: AiChatMessageStream,
): ToolRegistry {
    // Its own block in the answer: the client renders the element, and markdown only treats it as
    // one when it stands alone.
    fun writeBlock(markup: String) {
        if (stream.snapshot().content.isNotBlank()) stream.append("\n\n")
        stream.append(markup)
    }

    return ToolRegistry.builder()
        .tool(ReadEmailTool(userId = userId, database = database, onEmailRead = ::writeBlock))
        .tool(SearchEmailsTool(userId = userId, database = database, onSearch = ::writeBlock))
        .tool(CreateLabelTool(userId = userId, database = database, onLabelCreated = ::writeBlock))
        .tool(
            LabelEmailTool(
                userId = userId,
                database = database,
                mailNotifier = mailNotifier,
                onLabelAttached = ::writeBlock,
            )
        )
        .tool(
            UnlabelEmailTool(
                userId = userId,
                database = database,
                mailNotifier = mailNotifier,
                onLabelDetached = ::writeBlock,
            )
        )
        .tool(SearchKnowledgeTool(userId = userId, store = knowledgeStore, onSearch = ::writeBlock))
        .tool(ReadKnowledgeTool(userId = userId, store = knowledgeStore, onRead = ::writeBlock))
        .tool(WriteKnowledgeTool(userId = userId, store = knowledgeStore, onWrite = ::writeBlock))
        .tool(DeleteKnowledgeTool(userId = userId, store = knowledgeStore, onDelete = ::writeBlock))
        .tool(
            RenameChatTool(
                userId = userId,
                chatId = chatId,
                database = database,
                chatNotifier = chatNotifier,
                onRenamed = ::writeBlock,
            )
        )
        .build()
}

/** Node names, so a run can be traced back to the graph without matching on property names. */
object ChatAgentGraph {
    const val RESPOND = "respond"
    const val EXECUTE_TOOLS = "executeTools"
    const val SEND_TOOL_RESULTS = "sendToolResults"
}

internal data class ChatTurn(
    val chatId: AiChat.Id,
    /** Owner of the chat. Everything the tools may touch is scoped to them. */
    val userId: User.Id,
    /** The turns before the one being answered, oldest first. */
    val history: List<Message>,
    /** The text of the user message this run answers. */
    val request: String,
    /** What of it the user wrote: the chat is named after that, not after our instructions. */
    val question: String = request,
) {
    sealed class Message {
        abstract val text: String

        data class User(override val text: String, val question: String = text) : Message()

        data class Agent(
            override val text: String,
            /** What the agent looked up for this answer, so the next turn does not repeat it. */
            val toolCalls: List<AiChatMessage.MessageContent.AgentMessageContent.ToolCall> = emptyList(),
        ) : Message()
    }
}

/**
 * The message as the model sees it, or null for one it cannot read (an unfinished answer of an
 * earlier crashed run).
 */
private fun AiChatMessage.asTurnMessage(): ChatTurn.Message? = when (val content = content) {
    is AiChatMessage.MessageContent.UserMessageContent -> content.asTurnMessage()
    is AiChatMessage.MessageContent.AgentMessageContent ->
        // An answer that is only tool calls still belongs in the history: what it looked up is
        // the part the next turn needs.
        if (content.text.isBlank() && content.toolCalls.isEmpty()) null
        else ChatTurn.Message.Agent(text = content.text, toolCalls = content.toolCalls)
}

/** With what its purpose asks of the model, which the user neither wrote nor sees. */
internal fun AiChatMessage.MessageContent.UserMessageContent.asTurnMessage(): ChatTurn.Message.User {
    val question = render()
    return when (purpose) {
        null -> ChatTurn.Message.User(question)
        AiChatMessage.MessageContent.UserMessageContent.Purpose.Search ->
            ChatTurn.Message.User(text = "$question\n\n${ChatAgent.SEARCH_INSTRUCTIONS}", question = question)
    }
}

/**
 * Flattens a prompt into the text the model gets. The references stay ids for now: resolving them
 * into subjects, label names and addresses is what the tools will do.
 */
private fun AiChatMessage.MessageContent.UserMessageContent.render(): String =
    segments.joinToString(" ") { segment ->
        when (segment) {
            is AiChatMessage.MessageContent.UserMessageContent.Segment.Text -> segment.content
            is AiChatMessage.MessageContent.UserMessageContent.Segment.Email -> "[email:${segment.id}]"
            is AiChatMessage.MessageContent.UserMessageContent.Segment.Label -> "[label:${segment.id}]"
            is AiChatMessage.MessageContent.UserMessageContent.Segment.Sender -> "[sender:${segment.id}]"
        }
    }.trim()
