import type {
    InboxConnection,
    OAuthProviderId,
    SubmitInboxFolder,
    SubmitInboxResult,
    WireAiScope,
} from "$lib/repository/InboxSetupRepository";

/** One connected mailbox, as `GET /api/users/me/inboxes` reports it. */
export type Inbox = {
    id: string;
    /** What the user calls it, or null for one nobody named -- see [inboxLabel]. */
    name: string | null;
    /** What it is marked with, `#rrggbb` in lower case, or null for one without a colour. */
    color: string | null;
    host: string;
    port: number;
    /** The imap login, which for most providers is the address itself. */
    username: string;
    /** Whether its importer is switched off. Nothing already imported is affected by that. */
    isPaused: boolean;
    /** The folders being synced, by name, alphabetically. */
    folders: string[];
    /** How many mails were imported through it -- what disconnecting it would take with it. */
    emailCount: number;
    /** The provider it was signed in to at, or null for one that logs in with a password. */
    oauthProvider: OAuthProviderId | null;
    /**
     * Whether the provider refused its sign-in. Nothing is imported until the user signs in there
     * again, which puts the new sign-in on this inbox.
     */
    requiresReauthentication: boolean;
};

const ENDPOINT = "/api/users/me/inboxes";

/** How importing one mail from its source went. */
export type ImportEmailResult =
    | {type: "imported"; id: string}
    /** The inbox holds this mail already, imported or uploaded before. */
    | {type: "already_exists"}
    /** The file is no mail the server can store; [reason] is its message, for the record. */
    | {type: "rejected"; reason: string | null};

/**
 * What a mailbox is called on screen: its name, and its login where it has none.
 *
 * The one place that falls back, so an inbox nobody named reads the same everywhere it is listed.
 */
export function inboxLabel(inbox: {name: string | null; username: string}): string {
    return inbox.name ?? inbox.username;
}

/** One folder's settings, as the edit screen reads them back and sends them again. */
export type InboxFolderSetting = {
    folderName: string;
    imapPush: boolean;
    aiImport: WireAiScope;
};

/** Everything the edit screen opens on. No password: the server never hands one out. */
export type InboxDetail = {
    id: string;
    /** See [Inbox.name]. */
    name: string | null;
    /** See [Inbox.color]. */
    color: string | null;
    host: string;
    port: number;
    username: string;
    isPaused: boolean;
    /**
     * The provider it was signed in to at, or null for one that logs in with a password. Such an
     * inbox stays on the connection the sign-in named; only its folders can be changed.
     */
    oauthProvider: OAuthProviderId | null;
    /** See [Inbox.requiresReauthentication]. */
    requiresReauthentication: boolean;
    folders: InboxFolderSetting[];
};

/**
 * The mailboxes this user has connected.
 *
 * Nothing is cached: the list is read when a screen shows it and again when something changed it,
 * and both of those are moments where a stale answer would be the wrong one. It is one short
 * query behind one request.
 */
export class InboxRepository {
    async list(signal?: AbortSignal): Promise<Inbox[]> {
        const response = await fetch(ENDPOINT, {credentials: "include", signal});
        if (!response.ok) throw new Error(`Could not read the inboxes: ${response.status}`);

        const body = await response.json();
        return (body.inboxes as any[]).map((inbox) => ({
            id: inbox.id as string,
            name: (inbox.name ?? null) as string | null,
            color: (inbox.color ?? null) as string | null,
            host: inbox.host as string,
            port: inbox.port as number,
            username: inbox.username as string,
            isPaused: (inbox.is_paused ?? false) as boolean,
            folders: (inbox.folders ?? []) as string[],
            emailCount: (inbox.email_count ?? 0) as number,
            oauthProvider: (inbox.oauth_provider ?? null) as OAuthProviderId | null,
            requiresReauthentication: (inbox.requires_reauthentication ?? false) as boolean,
        }));
    }

    /**
     * One mailbox with the settings behind it, which the listing does not carry.
     *
     * The listing is what a table shows and holds folder names only; this is what a form opens on.
     */
    async get(id: string, signal?: AbortSignal): Promise<InboxDetail> {
        const response = await fetch(`${ENDPOINT}/${encodeURIComponent(id)}`, {credentials: "include", signal});
        if (!response.ok) throw new Error(`Could not read the inbox: ${response.status}`);

        const body = await response.json();
        return {
            id: body.id as string,
            name: (body.name ?? null) as string | null,
            color: (body.color ?? null) as string | null,
            host: body.host as string,
            port: body.port as number,
            username: body.username as string,
            isPaused: (body.is_paused ?? false) as boolean,
            oauthProvider: (body.oauth_provider ?? null) as OAuthProviderId | null,
            requiresReauthentication: (body.requires_reauthentication ?? false) as boolean,
            folders: ((body.folders ?? []) as any[]).map((folder) => ({
                folderName: folder.folder_name as string,
                imapPush: (folder.imap_push ?? false) as boolean,
                aiImport: folder.ai_import as WireAiScope,
            })),
        };
    }

    /**
     * Saves an edited mailbox.
     *
     * [folders] is the complete set the screen is showing, not a change to it: anything left out
     * is a folder the user took out. An empty password keeps the stored one, and a null [name]
     * or [color] leaves the mailbox without one.
     */
    async update(
        id: string,
        imap: InboxConnection,
        folders: SubmitInboxFolder[],
        name: string | null,
        color: string | null,
        signal?: AbortSignal,
    ): Promise<SubmitInboxResult> {
        const response = await fetch(`${ENDPOINT}/${encodeURIComponent(id)}`, {
            method: "PUT",
            credentials: "include",
            headers: {"content-type": "application/json"},
            body: JSON.stringify({
                name,
                color,
                imap,
                folder_settings: folders.map((folder) => ({
                    folder_name: folder.folderName,
                    imap_push: folder.imapPush,
                    ai_import: folder.aiImport,
                })),
            }),
            signal,
        });

        if (response.status === 409) return {type: "conflict"};
        if (!response.ok) throw new Error(`Could not save the inbox: ${response.status}`);
        return {type: "created", id};
    }

    /**
     * Renames a mailbox and answers the name as it is stored: trimmed, and null for one left
     * without a name.
     *
     * Its own request rather than [update]: that one saves the whole mailbox and restarts its
     * importer, which a name has nothing to do with.
     */
    async rename(id: string, name: string | null, signal?: AbortSignal): Promise<string | null> {
        const response = await fetch(`${ENDPOINT}/${encodeURIComponent(id)}/name`, {
            method: "PUT",
            credentials: "include",
            headers: {"content-type": "application/json"},
            body: JSON.stringify({name}),
            signal,
        });
        if (!response.ok) throw new Error(`Could not rename the inbox: ${response.status}`);

        const body = await response.json();
        return (body.name ?? null) as string | null;
    }

    /**
     * Changes the colour of a mailbox and answers it as it is stored, `#rrggbb` in lower case, or
     * null for one left without a colour. Its own request for the same reason as [rename].
     */
    async setColor(id: string, color: string | null, signal?: AbortSignal): Promise<string | null> {
        const response = await fetch(`${ENDPOINT}/${encodeURIComponent(id)}/color`, {
            method: "PUT",
            credentials: "include",
            headers: {"content-type": "application/json"},
            body: JSON.stringify({color}),
            signal,
        });
        if (!response.ok) throw new Error(`Could not change the colour of the inbox: ${response.status}`);

        const body = await response.json();
        return (body.color ?? null) as string | null;
    }

    /**
     * Stops or restarts the import for a mailbox.
     *
     * Nothing is deleted either way -- this only decides whether the importer runs, which is what
     * makes it the gentler answer to "make this stop" than disconnecting.
     */
    async setPaused(id: string, paused: boolean, signal?: AbortSignal): Promise<void> {
        const response = await fetch(`${ENDPOINT}/${encodeURIComponent(id)}/${paused ? "pause" : "resume"}`, {
            method: "POST",
            credentials: "include",
            signal,
        });
        if (!response.ok) throw new Error(`Could not ${paused ? "pause" : "resume"} the inbox: ${response.status}`);
    }

    /**
     * Disconnects a mailbox and answers how many mails went with it.
     *
     * Everything imported through it is deleted server-side; the count is confirmed here rather
     * than assumed, because mail may have arrived between the list being read and this call.
     */
    async remove(id: string, signal?: AbortSignal): Promise<number> {
        const response = await fetch(`${ENDPOINT}/${encodeURIComponent(id)}`, {
            method: "DELETE",
            credentials: "include",
            signal,
        });
        if (!response.ok) throw new Error(`Could not delete the inbox: ${response.status}`);

        const body = await response.json();
        return (body.deleted_emails ?? 0) as number;
    }

    /**
     * Imports a mail into a mailbox from its source, the content of an `.eml` file.
     *
     * The server takes it the way its importer takes a mail off the IMAP server, so a mail the
     * inbox holds already is answered as such rather than stored twice. Anything but those three
     * answers is thrown.
     */
    async importEml(id: string, source: Blob, signal?: AbortSignal): Promise<ImportEmailResult> {
        const response = await fetch(`${ENDPOINT}/${encodeURIComponent(id)}/import?type=eml`, {
            method: "POST",
            credentials: "include",
            headers: {"content-type": "message/rfc822"},
            body: source,
            signal,
        });

        if (response.status === 201) return {type: "imported", id: (await response.json()).id as string};
        if (response.status === 409) return {type: "already_exists"};
        if (response.status === 400) {
            const body = await response.json().catch(() => null);
            return {type: "rejected", reason: (body?.error?.message ?? null) as string | null};
        }
        throw new Error(`Could not import the mail: ${response.status}`);
    }
}
