import type {InboxDetail, InboxFolderSetting} from "$lib/repository/InboxRepository";
import type {
    FolderNode,
    ImapHostOutcome,
    ImapLoginOutcome,
    InboxSetupRepository,
    InboxConnection,
    OAuthOnboarding,
    OAuthProviderId,
    SubmitInboxFolder,
    SubmitInboxResult,
    WireAiScope,
} from "$lib/repository/InboxSetupRepository";

/**
 * What makes this form edit an inbox rather than create one.
 *
 * The two are the same form: the same fields, the same checks against the same server, the same
 * folder table. Only two things differ, and they are both in here -- the checks go to the routes
 * for an existing mailbox (which fill in the stored password when none was typed), and saving
 * writes to it instead of creating a second one.
 */
export type InboxEditing = {
    inboxId: string;
    save: (
        imap: InboxConnection,
        folders: SubmitInboxFolder[],
        name: string | null,
        color: string | null,
    ) => Promise<SubmitInboxResult>;
};

/**
 * How long the form stays quiet before it asks the server.
 *
 * Every test opens a real connection to somebody else's mail server, so this is not about saving
 * a round trip -- it is about not knocking on `imap.exampl`, `imap.example`, `imap.example.c` on
 * the way to `imap.example.com`. Credentials get longer than the host: a password is typed in one
 * go, and a wrong-looking attempt on the way through it is what gets an account locked out.
 */
const HOST_DEBOUNCE_MS = 500;
const LOGIN_DEBOUNCE_MS = 900;

/** What imap over tls runs on, and what the field starts on. */
export const DEFAULT_IMAP_PORT = 993;

/** The steps of "new inbox", in order. What the progress indicator walks through. */
export const SETUP_STEPS = ["server", "credentials", "folders"] as const;
export type SetupStep = (typeof SETUP_STEPS)[number];

/** Where the host check stands, for the host and port currently in the form. */
export type ImapServerTest =
    | {type: "idle"}
    | {type: "testing"}
    | {type: "reachable"; capabilities: string[]}
    | {type: "unreachable"; outcome: ImapHostOutcome}
    /** The test itself did not happen. Says nothing about the host. */
    | {type: "failed"};

/** Where the credentials check stands. */
export type ImapLoginTestState =
    | {type: "idle"}
    | {type: "testing"}
    | {type: "authenticated"}
    /** The server read them and said no, or the connection went away. */
    | {type: "rejected"; outcome: ImapLoginOutcome}
    /** The test itself did not happen. */
    | {type: "failed"};

/** Where creating the inbox stands. */
export type SubmitState =
    | {type: "idle"}
    | {type: "saving"}
    /** The user already has this mailbox. */
    | {type: "conflict"}
    | {type: "failed"};

/** How far the folder scan has got. */
export type FolderScanState =
    | {type: "idle"}
    /** Connected, waiting for the folder list. Nothing to show yet. */
    | {type: "listing"}
    /** The tree is up; [counted] of [total] folders have their numbers. */
    | {type: "counting"; counted: number; total: number}
    | {type: "done"}
    | {type: "failed"; outcome: string | null};

/**
 * How far back the assistant reads in a folder. Not what is imported -- every mail of an enabled
 * folder is; this is only how much of it the ai is put through, which is the part that costs.
 *
 * Per folder, because a Sent is not an INBOX.
 */
export type AiProcessingMode =
    /** Only what arrives from now on. */
    | {type: "new_only"}
    /** The newest [count] mails, and then whatever arrives. */
    | {type: "newest"; count: number}
    /** Everything sent on or after [date] (`yyyy-mm-dd`). */
    | {type: "since"; date: string}
    /** The whole folder, however far back it goes. */
    | {type: "all"};

/** One row of the folder table. */
export type FolderRow = {
    fullName: string;
    name: string;
    /** Nesting level, straight off the path: 0 is a root folder. What indents the row. */
    depth: number;
    /** The folder this one sits in, or null at the root. */
    parentFullName: string | null;
    /** `INBOX`, `SENT`, `SPAM`, `TRASH`, `DRAFTS`, or null. */
    specialType: string | null;
    /** Whether anything sits inside it -- only those get a collapse control. */
    hasChildren: boolean;
    /** Whether this folder is imported at all. */
    enabled: boolean;
    /**
     * Whether the folder is watched over an open connection (imap IDLE) rather than picked up by
     * the next poll. Costs a connection held open per folder, which is why it is per folder and
     * not a switch for the whole account.
     */
    realtime: boolean;
    /** Null until counted, and after a folder that could not be read. */
    mailCount: number | null;
    oldestMailAt: string | null;
    /** Whether the numbers above are in, so a row can show a placeholder until they are. */
    counted: boolean;
    aiProcessing: AiProcessingMode;
};

/**
 * The "new inbox" form, over its three steps.
 *
 * Each step checks itself against the server while it is being filled in, and the step after it
 * only opens once that check came back good: a host that answers, then credentials it accepts,
 * then the folders behind them. Finding out at the end that the port was wrong is one round of
 * typing too late, and every check here costs a real connection to somebody's mail server, which
 * is what the debounces are about.
 *
 * Only ever one check is outstanding per step. Editing cancels what was scheduled *and* what is
 * already on its way, and invalidates the steps that were built on it -- a new host cannot keep
 * the login that was verified against the old one.
 */
export class NewEmailAccountViewModel {
    step: SetupStep = $state("server");

    /**
     * What the user calls the mailbox. Optional, and checked against nothing: one left empty is
     * a mailbox shown by its login.
     */
    name = $state("");

    /** What the mailbox is marked with, `#rrggbb`, or null for none. Optional like the name. */
    color: string | null = $state(null);

    host = $state("");
    port = $state(DEFAULT_IMAP_PORT);
    imapServerTest: ImapServerTest = $state({type: "idle"});

    username = $state("");
    password = $state("");
    imapLoginTest: ImapLoginTestState = $state({type: "idle"});

    folders: FolderRow[] = $state([]);
    folderScan: FolderScanState = $state({type: "idle"});

    /** Folders whose children are hidden. By full name, so it survives the rows being replaced. */
    collapsed: string[] = $state([]);

    submitState: SubmitState = $state({type: "idle"});

    /** The sign-in at a provider this form continues, if it does. See [continueOAuthOnboarding]. */
    oauthOnboarding: OAuthOnboarding | null = $state(null);
    /** The settings were opened on a sign-in the server no longer has -- it is only kept for a while. */
    oauthOnboardingExpired = $state(false);

    /**
     * The provider the mailbox being edited was signed in to at, or null. Its connection is the
     * sign-in's and has nothing to check or change; only its folders are edited.
     */
    signedInWith: OAuthProviderId | null = $state(null);

    /**
     * Whether the provider refused the sign-in of the mailbox being edited. Signing in there again
     * is the only thing that helps, so the form says that instead of offering its folders.
     */
    requiresReauthentication = $state(false);

    /**
     * Whether the sign-in this form continued was the one an existing inbox was waiting for. The
     * inbox has its tokens back then, and there is nothing to set up.
     */
    reauthenticated = $state(false);

    #hostDebounce: ReturnType<typeof setTimeout> | null = null;
    #hostRunning: AbortController | null = null;
    #loginDebounce: ReturnType<typeof setTimeout> | null = null;
    #loginRunning: AbortController | null = null;
    #scanRunning: AbortController | null = null;
    #submitRunning: AbortController | null = null;

    /** What the debounce above is waiting to run, kept so [submit] can run it straight away. */
    #hostPending: (() => void) | null = null;
    #loginPending: (() => void) | null = null;

    /** The settings a folder already has, by name. Empty while creating; see [prefill]. */
    #storedSettings = new Map<string, InboxFolderSetting>();

    constructor(
        private readonly inboxSetup: InboxSetupRepository,
        /** Absent while creating. See [InboxEditing]. */
        private readonly editing?: InboxEditing,
    ) {}

    /** Whether this form is editing a mailbox that exists rather than creating one. */
    get isEditing(): boolean {
        return this.editing !== undefined;
    }

    /**
     * Opens the form on a mailbox that exists.
     *
     * The password stays empty on purpose: the server never hands one out, and an empty one means
     * "unchanged" everywhere it is sent. The folder settings are kept aside rather than applied
     * now -- the rows they belong to do not exist until the scan has read the mailbox.
     *
     * A mailbox signed in to at a provider has nothing to check: the server logs in with the
     * sign-in, so the form starts out as if both checks had passed.
     */
    prefill(detail: InboxDetail) {
        this.#storedSettings = new Map(detail.folders.map((folder) => [folder.folderName, folder]));
        this.name = detail.name ?? "";
        this.color = detail.color;
        this.host = detail.host;
        this.port = detail.port;
        this.username = detail.username;
        this.password = "";
        this.step = "server";
        this.signedInWith = detail.oauthProvider;
        this.requiresReauthentication = detail.requiresReauthentication;
        if (detail.oauthProvider) {
            // Refused by the provider: there is no folder to read until the user signs in again.
            if (detail.requiresReauthentication) return;
            this.imapServerTest = {type: "reachable", capabilities: []};
            this.imapLoginTest = {type: "authenticated"};
            return;
        }
        this.#scheduleHostTest();
        this.#scheduleLoginTest();
    }

    /** The host answered, so the credentials step has something to log in to. */
    canLeaveServerStep = $derived(this.imapServerTest.type === "reachable");

    /** The credentials work, so the folders behind them can be listed. */
    canLeaveCredentialsStep = $derived(this.imapLoginTest.type === "authenticated");

    /** Whether [step] can be opened at all -- what the progress indicator greys out. */
    canEnter(step: SetupStep): boolean {
        if (step === "server") return true;
        if (step === "credentials") return this.canLeaveServerStep;
        return this.canLeaveServerStep && this.canLeaveCredentialsStep;
    }

    /** The rows to draw: everything whose parents are all expanded. */
    visibleFolders = $derived(
        this.folders.filter((folder) => {
            let parent = folder.parentFullName;
            while (parent !== null) {
                if (this.collapsed.includes(parent)) return false;
                parent = this.folders.find((row) => row.fullName === parent)?.parentFullName ?? null;
            }
            return true;
        }),
    );

    /**
     * Picks up a sign-in at a provider that came back, at the folders.
     *
     * The first two steps are skipped, not filled in: the provider named the server and the
     * address, and the sign-in there is what their checks would have found out. Typing into
     * either of them afterwards leaves the sign-in behind and makes this an ordinary form again.
     */
    async continueOAuthOnboarding(id: string) {
        this.reset();

        const onboarding = await this.inboxSetup.oauthOnboarding(id).catch(() => null);
        if (!onboarding) {
            this.oauthOnboardingExpired = true;
            return;
        }

        this.host = onboarding.host;
        this.port = onboarding.port;
        this.username = onboarding.username;
        if (onboarding.reauthenticatedInboxId) {
            this.signedInWith = onboarding.provider;
            this.reauthenticated = true;
            return;
        }

        this.oauthOnboarding = onboarding;
        this.imapServerTest = {type: "reachable", capabilities: []};
        this.imapLoginTest = {type: "authenticated"};
        this.goTo("folders");
    }

    setHost(value: string) {
        this.oauthOnboarding = null;
        this.host = value;
        this.#invalidateLogin();
        this.#scheduleHostTest();
    }

    setPort(value: number) {
        this.oauthOnboarding = null;
        this.port = value;
        this.#invalidateLogin();
        this.#scheduleHostTest();
    }

    setUsername(value: string) {
        this.oauthOnboarding = null;
        this.username = value;
        this.#invalidateFolders();
        this.#scheduleLoginTest();
    }

    setPassword(value: string) {
        this.oauthOnboarding = null;
        this.password = value;
        this.#invalidateFolders();
        this.#scheduleLoginTest();
    }

    /** Moves to [step], if it is open. The folder scan starts on arriving there, not before. */
    goTo(step: SetupStep) {
        if (!this.canEnter(step)) return;
        this.step = step;
        if (step === "folders" && this.folderScan.type === "idle") void this.#scanFolders();
    }

    /** The "next" button: one step along from where the form is. */
    goToNextStep() {
        const next = SETUP_STEPS[SETUP_STEPS.indexOf(this.step) + 1];
        if (next) this.goTo(next);
    }

    /**
     * What the Enter key does: whatever the primary button would.
     *
     * And when that button is not ready yet, the thing that makes it ready sooner -- a check
     * still sitting out its debounce runs now. Enter right after typing a host would otherwise do
     * nothing at all for half a second, which reads as a key that only sometimes works. It never
     * navigates on its own once the answer arrives: that would move the form under a user who has
     * already started typing somewhere else.
     */
    submit() {
        const next = SETUP_STEPS[SETUP_STEPS.indexOf(this.step) + 1];
        if (!next) return;

        if (this.canEnter(next)) {
            this.goTo(next);
            return;
        }

        if (this.step === "server") this.#fireHostTestNow();
        else this.#fireLoginTestNow();
    }

    /**
     * Runs the scheduled host check now, if one is waiting.
     *
     * Per check rather than "whatever the current step is waiting on": the two debounces run
     * independently of where the form is standing -- a login check is scheduled the moment both
     * credential fields are filled, which can happen while the server step is still showing.
     */
    #fireHostTestNow() {
        const pending = this.#hostPending;
        if (this.#hostDebounce !== null) clearTimeout(this.#hostDebounce);
        this.#hostDebounce = null;
        this.#hostPending = null;
        pending?.();
    }

    #fireLoginTestNow() {
        const pending = this.#loginPending;
        if (this.#loginDebounce !== null) clearTimeout(this.#loginDebounce);
        this.#loginDebounce = null;
        this.#loginPending = null;
        pending?.();
    }

    toggleFolder(fullName: string) {
        const folder = this.folders.find((row) => row.fullName === fullName);
        if (folder) folder.enabled = !folder.enabled;
    }

    /** The folders that are actually being kept -- what the submit is made of. */
    keptFolders = $derived(this.folders.filter((folder) => folder.enabled));

    /**
     * Whether the form can be sent.
     *
     * The tree arrives before the counting does, so a scan that is still counting is no reason to
     * wait: the folders and their settings are all there. An inbox with no folder is not, and the
     * server refuses it.
     */
    canSubmit = $derived(
        this.step === "folders" && this.submitState.type !== "saving" && this.keptFolders.length > 0,
    );

    toggleRealtime(fullName: string) {
        const folder = this.folders.find((row) => row.fullName === fullName);
        if (folder) folder.realtime = !folder.realtime;
    }

    toggleCollapsed(fullName: string) {
        this.collapsed = this.collapsed.includes(fullName)
            ? this.collapsed.filter((name) => name !== fullName)
            : [...this.collapsed, fullName];
    }

    setAiProcessing(fullName: string, mode: AiProcessingMode) {
        const folder = this.folders.find((row) => row.fullName === fullName);
        if (folder) folder.aiProcessing = mode;
    }

    /**
     * Creates the inbox. Answers whether it worked, which is what the dialog closes on.
     *
     * Only the folders that are being kept are sent; the ones switched off are not settings the
     * server has any use for.
     */
    async submitInbox(): Promise<boolean> {
        if (!this.canSubmit) return false;

        const running = new AbortController();
        this.#submitRunning?.abort();
        this.#submitRunning = running;
        this.submitState = {type: "saving"};

        try {
            const imap = {
                host: this.host.trim(),
                port: this.port,
                username: this.username.trim(),
                password: this.password,
            };
            const folders = this.keptFolders.map(toSubmitFolder);
            const name = this.name.trim() || null;
            const color = this.color;
            const result = this.editing
                ? await this.editing.save(imap, folders, name, color)
                : this.oauthOnboarding
                  ? await this.inboxSetup.submitOAuthInbox(this.oauthOnboarding.id, folders, name, color, running.signal)
                  : await this.inboxSetup.submitInbox(imap, folders, name, color, running.signal);
            if (running.signal.aborted) return false;

            if (result.type === "conflict") {
                this.submitState = {type: "conflict"};
                return false;
            }
            this.submitState = {type: "idle"};
            return true;
        } catch {
            if (running.signal.aborted) return false;
            this.submitState = {type: "failed"};
            return false;
        } finally {
            if (this.#submitRunning === running) this.#submitRunning = null;
        }
    }

    /** Back to an empty form, so the next inbox does not start inside the last one. */
    reset() {
        this.dispose();
        this.step = "server";
        this.name = "";
        this.color = null;
        this.host = "";
        this.port = DEFAULT_IMAP_PORT;
        this.imapServerTest = {type: "idle"};
        this.username = "";
        this.password = "";
        this.imapLoginTest = {type: "idle"};
        this.folders = [];
        this.collapsed = [];
        this.folderScan = {type: "idle"};
        this.submitState = {type: "idle"};
        this.oauthOnboarding = null;
        this.oauthOnboardingExpired = false;
        this.signedInWith = null;
        this.requiresReauthentication = false;
        this.reauthenticated = false;
    }

    /** Called when the dialog closes, so no check and no scan outlives it. */
    dispose() {
        this.#cancelHostTest();
        this.#cancelLoginTest();
        this.#scanRunning?.abort();
        this.#scanRunning = null;
        this.#submitRunning?.abort();
        this.#submitRunning = null;
        if (this.submitState.type === "saving") this.submitState = {type: "idle"};
        // A check that was cut off never reached a verdict; left as `testing` it would greet the
        // next opening with a stuck spinner.
        if (this.imapServerTest.type === "testing") this.imapServerTest = {type: "idle"};
        if (this.imapLoginTest.type === "testing") this.imapLoginTest = {type: "idle"};
    }

    /** A new host is not the one the login was verified against, so that verdict is gone. */
    #invalidateLogin() {
        this.#cancelLoginTest();
        this.imapLoginTest = {type: "idle"};
        this.#invalidateFolders();
    }

    #invalidateFolders() {
        this.#scanRunning?.abort();
        this.#scanRunning = null;
        this.folders = [];
        this.collapsed = [];
        this.folderScan = {type: "idle"};
    }

    #cancelHostTest() {
        if (this.#hostDebounce !== null) clearTimeout(this.#hostDebounce);
        this.#hostDebounce = null;
        this.#hostPending = null;
        this.#hostRunning?.abort();
        this.#hostRunning = null;
    }

    #cancelLoginTest() {
        if (this.#loginDebounce !== null) clearTimeout(this.#loginDebounce);
        this.#loginDebounce = null;
        this.#loginPending = null;
        this.#loginRunning?.abort();
        this.#loginRunning = null;
    }

    #scheduleHostTest() {
        this.#cancelHostTest();

        const host = this.host.trim();
        const port = this.port;
        // The server rejects these, and there is nothing to say about a form this empty anyway.
        if (host === "" || !Number.isInteger(port) || port < 1 || port > 65535) {
            this.imapServerTest = {type: "idle"};
            return;
        }

        this.#hostPending = () => void this.#testImapServer(host, port);
        this.#hostDebounce = setTimeout(() => this.#fireHostTestNow(), HOST_DEBOUNCE_MS);
    }

    async #testImapServer(host: string, port: number) {
        const running = new AbortController();
        this.#hostRunning = running;
        this.imapServerTest = {type: "testing"};

        try {
            const result = await this.inboxSetup.testImapHost(host, port, running.signal);
            // A newer test took over while this one was on its way; its answer is the current one.
            if (running.signal.aborted) return;
            this.imapServerTest = result.reachable
                ? {type: "reachable", capabilities: result.capabilities}
                : {type: "unreachable", outcome: result.outcome};
        } catch {
            if (running.signal.aborted) return;
            this.imapServerTest = {type: "failed"};
        } finally {
            if (this.#hostRunning === running) this.#hostRunning = null;
        }
    }

    #scheduleLoginTest() {
        this.#cancelLoginTest();

        const username = this.username.trim();
        const password = this.password;
        // Editing: an empty password means the stored one, so there is something to check even
        // before anything is typed. Creating: there is not.
        if (username === "" || (password === "" && !this.isEditing)) {
            this.imapLoginTest = {type: "idle"};
            return;
        }

        this.#loginPending = () => void this.#testImapLogin(this.host.trim(), this.port, username, password);
        this.#loginDebounce = setTimeout(() => this.#fireLoginTestNow(), LOGIN_DEBOUNCE_MS);
    }

    async #testImapLogin(host: string, port: number, username: string, password: string) {
        const running = new AbortController();
        this.#loginRunning = running;
        this.imapLoginTest = {type: "testing"};

        try {
            const result = await this.inboxSetup.testImapLogin(
                host,
                port,
                username,
                password,
                running.signal,
                this.editing?.inboxId,
            );
            if (running.signal.aborted) return;
            this.imapLoginTest = result.authenticated
                ? {type: "authenticated"}
                : {type: "rejected", outcome: result.outcome};
        } catch {
            if (running.signal.aborted) return;
            this.imapLoginTest = {type: "failed"};
        } finally {
            if (this.#loginRunning === running) this.#loginRunning = null;
        }
    }

    /**
     * Reads the folders, filling the table in as they arrive.
     *
     * The tree lands in one go and the numbers trickle in after it, which is the whole point of
     * the stream: on a real mailbox the counting is seconds of work, and a user watching rows
     * fill in can see that something is being looked through.
     */
    async #scanFolders() {
        const running = new AbortController();
        this.#scanRunning = running;
        this.folders = [];
        this.folderScan = {type: "listing"};

        try {
            for await (const event of this.inboxSetup.streamFolders(
                this.host.trim(),
                this.port,
                this.username.trim(),
                this.password,
                running.signal,
                this.editing?.inboxId,
                this.oauthOnboarding?.id,
            )) {
                if (running.signal.aborted) return;

                switch (event.type) {
                    case "folders":
                        this.folders = toRows(event.folders, this.#storedSettings);
                        this.folderScan = {type: "counting", counted: 0, total: event.folders.length};
                        break;

                    case "stats": {
                        const folder = this.folders.find((row) => row.fullName === event.stats.fullName);
                        if (folder) {
                            folder.mailCount = event.stats.mailCount;
                            folder.oldestMailAt = event.stats.oldestMailAt;
                            folder.counted = true;
                        }
                        if (this.folderScan.type === "counting") {
                            this.folderScan = {
                                type: "counting",
                                counted: this.folderScan.counted + 1,
                                total: this.folderScan.total,
                            };
                        }
                        break;
                    }

                    case "done":
                        this.folderScan = {type: "done"};
                        break;

                    case "error":
                        this.folderScan = {type: "failed", outcome: event.outcome};
                        break;
                }
            }

            // The stream ended without saying so -- treat what did arrive as all there is.
            if (this.folderScan.type === "listing" || this.folderScan.type === "counting") {
                this.folderScan = {type: "done"};
            }
        } catch {
            if (running.signal.aborted) return;
            this.folderScan = {type: "failed", outcome: null};
        } finally {
            if (this.#scanRunning === running) this.#scanRunning = null;
        }
    }
}

/**
 * The folder list as the table holds it: nesting resolved, and the INBOX switched on.
 *
 * The INBOX by default and nothing else -- for being imported and for being watched live. It is
 * the folder everybody means by "my mail", while a Trash or a Spam pulled in by default would
 * import exactly what the user threw away, and watching every folder live would hold a connection
 * open per folder for mail nobody is waiting on.
 */
/**
 * One row as the submit endpoint takes it.
 *
 * The date is read as local midnight rather than UTC: the user picked a day in the calendar in
 * front of them, and "everything from the 5th" should mean their 5th, not a boundary that lands
 * mid-afternoon on the 4th for anybody east of London.
 */
function toSubmitFolder(row: FolderRow): SubmitInboxFolder {
    let aiImport: WireAiScope;
    switch (row.aiProcessing.type) {
        case "all":
            aiImport = {type: "all_messages"};
            break;
        case "newest":
            aiImport = {type: "newest_messages", count: row.aiProcessing.count};
            break;
        case "since": {
            const [year, month, day] = row.aiProcessing.date.split("-").map(Number);
            aiImport = {type: "after_date", timestamp: Math.floor(new Date(year, month - 1, day).getTime() / 1000)};
            break;
        }
        default:
            aiImport = {type: "only_new_messages"};
    }
    return {folderName: row.fullName, imapPush: row.realtime, aiImport};
}

function toRows(folders: FolderNode[], stored: Map<string, InboxFolderSetting>): FolderRow[] {
    const parentOf = (folder: FolderNode) =>
        folder.path.length > 1 ? folder.path.slice(0, -1).join(folder.delimiter) : null;
    const parents = new Set(folders.map(parentOf).filter((name): name is string => name !== null));

    return folders.map((folder) => {
        // A folder that is already configured opens on what it is set to; one that has appeared in
        // the mailbox since is off, like any folder nobody has picked.
        const settings = stored.get(folder.fullName);
        return {
            fullName: folder.fullName,
            name: folder.name,
            depth: folder.path.length - 1,
            parentFullName: parentOf(folder),
            specialType: folder.specialType,
            hasChildren: parents.has(folder.fullName),
            enabled: settings !== undefined || (stored.size === 0 && folder.specialType === "INBOX"),
            realtime: settings?.imapPush ?? (stored.size === 0 && folder.specialType === "INBOX"),
            mailCount: null,
            oldestMailAt: null,
            counted: false,
            aiProcessing: settings ? fromWire(settings.aiImport) : {type: "new_only"},
        };
    });
}

/** The stored scope as the table holds it. `newest_messages` never survives storage. */
function fromWire(scope: WireAiScope): AiProcessingMode {
    if (scope.type === "all_messages") return {type: "all"};
    if (scope.type === "after_date" && typeof scope.timestamp === "number") {
        const date = new Date(scope.timestamp * 1000);
        const iso = [
            date.getFullYear(),
            String(date.getMonth() + 1).padStart(2, "0"),
            String(date.getDate()).padStart(2, "0"),
        ].join("-");
        return {type: "since", date: iso};
    }
    return {type: "new_only"};
}
