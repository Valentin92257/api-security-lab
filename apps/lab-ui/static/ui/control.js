const base = "/control/v1";
const trialPath = id => "/trials/" + encodeURIComponent(id);

export function createControlClient(onExpired) {
    let bearer = "";

    async function send(path, {
        signal, method = "GET", authorization = bearer, signingIn = false, headers = {}, body,
    } = {}) {
        let response;
        try {
            response = await fetch(base + path, {
                method, signal, cache: "no-store", credentials: "omit", redirect: "error",
                headers: {
                    Accept: "application/json, application/problem+json",
                    Authorization: "Bearer " + authorization,
                    ...headers,
                },
                body,
            });
        } catch (error) {
            if (signal?.aborted) throw error;
            throw new ControlError(0, "Нет связи с Control");
        }

        if (!response.ok) {
            if (response.status === 401 && !signingIn && !signal?.aborted && authorization === bearer) {
                bearer = "";
                onExpired();
            }
            const problem = await response.json().catch(() => null);
            if (!problem && response.status >= 502) throw new ControlError(0, "Нет связи с Control");
            throw new ControlError(response.status, problem?.title, problem?.requestId);
        }

        try {
            return {status: response.status, body: await response.json()};
        } catch (error) {
            if (signal?.aborted) throw error;
            throw new ControlError(0, "Control вернул нечитаемый ответ");
        }
    }

    const request = async (path, options) => (await send(path, options)).body;

    return {
        hasSession: () => bearer !== "",
        signOut: () => { bearer = ""; },
        async signIn(token, signal) {
            await request("/scenarios", {signal, authorization: token, signingIn: true});
            signal.throwIfAborted();
            bearer = token;
        },
        scenarios: signal => request("/scenarios", {signal}),
        trials: (limit, offset, signal) => request("/trials?" + new URLSearchParams({limit, offset}), {signal}),
        async start(body, key, signal) {
            const response = await send("/trials", {
                method: "POST", signal, body: JSON.stringify(body),
                headers: {"Content-Type": "application/json", "Idempotency-Key": key},
            });
            return {trial: response.body, replayed: response.status === 200};
        },
        trial: (id, signal) => request(trialPath(id), {signal}),
        report: (id, signal) => request(trialPath(id) + "/report", {signal}),
        cancel: (id, signal) => request(trialPath(id) + "/cancel", {method: "POST", signal}),
        steps(id, {limit, offset, mode, requestIds = []}, signal) {
            const query = new URLSearchParams({limit, offset});
            if (mode) query.set("mode", mode);
            for (const requestId of requestIds) query.append("requestId", requestId);
            return request(trialPath(id) + "/steps?" + query, {signal});
        },
    };
}

class ControlError extends Error {
    constructor(status, title, requestId) {
        super(typeof title === "string" && title ? title : "Ошибка запроса (" + status + ")");
        this.status = status;
        this.requestId = typeof requestId === "string" ? requestId : "";
    }
}
