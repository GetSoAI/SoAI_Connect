// Page side of authenticated WebUI file downloads for res/raw/web_download.js.
// SPDX-License-Identifier: MIT

(() => {
    const channel = window.soaiConnectDownloads;
    if (!channel || window.top !== window) return;

    const CHUNK_BYTES = 512 * 1024;
    const IDLE_MILLIS = 60_000;
    const blobs = new Map();
    const createObjectURL = URL.createObjectURL.bind(URL);
    const revokeObjectURL = URL.revokeObjectURL.bind(URL);
    let active = null;
    let lastIdentifier = 0;

    URL.createObjectURL = (source) => {
        const url = createObjectURL(source);
        if (source instanceof Blob) blobs.set(url, source);
        return url;
    };
    URL.revokeObjectURL = (url) => {
        blobs.delete(String(url));
        revokeObjectURL(url);
    };

    const send = (type, transfer, details = {}) => {
        if (typeof details.name === 'string') details.name = details.name.slice(0, 1024);
        channel.postMessage(JSON.stringify({ type, id: transfer.id, ...details }));
    };

    const bounded = async (transfer, operation) => {
        const deadline = new Promise((_, reject) => {
            transfer.timeout = () => reject(new Error('timeout'));
            transfer.timer = setTimeout(transfer.timeout, IDLE_MILLIS);
        });
        try {
            return await Promise.race([operation, deadline]);
        } finally {
            clearTimeout(transfer.timer);
        }
    };

    const waitForReply = (transfer) =>
        new Promise((resolve) => {
            transfer.resolve = resolve;
        });

    const cancel = (transfer) => {
        transfer.cancelled = true;
        transfer.abort.abort();
        transfer.timeout?.();
    };

    channel.onmessage = (event) => {
        const reply = JSON.parse(event.data);
        const transfer = active;
        if (!transfer || reply.id !== transfer.id) return;
        if (reply.type === 'choosing') {
            clearTimeout(transfer.timer);
            return;
        }
        if (reply.type === 'preparing') {
            clearTimeout(transfer.timer);
            transfer.timer = setTimeout(transfer.timeout, IDLE_MILLIS);
            return;
        }
        if (reply.type === 'continue') {
            transfer.resolve?.();
            return;
        }
        cancel(transfer);
    };

    const responseFilename = (response) => {
        const disposition = response.headers.get('content-disposition') ?? '';
        const encoded = /filename\*=(?:UTF-8'')?([^;]+)/i.exec(disposition)?.[1];
        if (encoded) {
            try {
                return decodeURIComponent(encoded.trim());
            } catch {
                return '';
            }
        }
        return /filename="?([^";]+)"?/i.exec(disposition)?.[1]?.trim() ?? '';
    };

    const openSource = async (transfer, link) => {
        if (link.blob) return { stream: link.blob.stream(), size: link.blob.size, name: link.name };
        const response = await fetch(link.url, {
            credentials: 'same-origin',
            signal: transfer.abort.signal,
            mode: link.url.protocol === 'data:' ? 'cors' : 'same-origin',
        });
        if (!response.ok || !response.body || response.status === 206 || response.headers.has('content-range')) {
            throw new Error('incomplete response');
        }
        const length = response.headers.get('content-length');
        if (length !== null && (!/^[0-9]+$/.test(length) || !Number.isSafeInteger(Number(length)))) {
            throw new Error('invalid length');
        }
        const size = length === null || response.headers.has('content-encoding') ? -1 : Number(length);
        return {
            stream: response.body,
            size,
            name: link.name || responseFilename(response) ||
                (link.url.protocol === 'data:' ? 'download' : decodeURIComponent(link.url.pathname.split('/').pop() ?? '')),
        };
    };

    const sendBytes = async (transfer, bytes) => {
        for (let offset = 0; offset < bytes.byteLength; offset += CHUNK_BYTES) {
            const accepted = waitForReply(transfer);
            const chunk = bytes.subarray(offset, offset + CHUNK_BYTES);
            const frame = new Uint8Array(chunk.byteLength + 8);
            const header = new DataView(frame.buffer);
            header.setInt32(0, transfer.id);
            header.setInt32(4, transfer.sequence++);
            frame.set(chunk, 8);
            channel.postMessage(frame.buffer);
            await bounded(transfer, accepted);
        }
        return bytes.byteLength;
    };

    const run = async (transfer, link) => {
        try {
            const source = await bounded(transfer, openSource(transfer, link));
            const accepted = waitForReply(transfer);
            send('request', transfer, { name: source.name, size: source.size });
            await bounded(transfer, accepted);
            const reader = source.stream.getReader();
            transfer.reader = reader;
            let size = 0;
            for (;;) {
                const { done, value } = await bounded(transfer, reader.read());
                if (transfer.cancelled) return;
                if (done) break;
                if (source.size >= 0 && value.byteLength > source.size - size) throw new Error('excess data');
                size += await sendBytes(transfer, value);
            }
            if (source.size >= 0 && size !== source.size) throw new Error('short response');
            send('finish', transfer, { size });
        } catch {
            if (!transfer.cancelled) send('failed', transfer, { name: link.name });
        } finally {
            transfer.abort.abort();
            if (transfer.reader) {
                transfer.reader.cancel().catch(() => {});
                transfer.reader.releaseLock();
            }
            if (active === transfer) active = null;
        }
    };

    window.addEventListener('pagehide', () => {
        if (!active) return;
        cancel(active);
        active = null;
    });

    window.addEventListener(
        'click',
        (event) => {
            const anchor = event
                .composedPath()
                .find((node) => node instanceof HTMLAnchorElement && node.hasAttribute('download'));
            if (!anchor || !anchor.href) return;
            const blob = blobs.get(anchor.href);
            const url = new URL(anchor.href, window.location.href);
            if (!blob && url.protocol !== 'data:' && url.origin !== window.location.origin) return;
            event.preventDefault();
            lastIdentifier += 1;
            const transfer = { id: lastIdentifier, sequence: 0, abort: new AbortController(), cancelled: false };
            if (active) {
                send('busy', transfer);
                return;
            }
            active = transfer;
            run(transfer, { blob, url, name: anchor.download });
        },
        true,
    );
})();
