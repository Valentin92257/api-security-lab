const base = "/control/v1";
const trialPath = id => "/trials/" + encodeURIComponent(id);

export function createControlClient(onExpired) {
    let bearer = "";

    async function request(path, {
        signal, method = "GET", authorization = bearer, signingIn = false,
    } = {}) {
        let response;
        try {
            response = await fetch(base + path, {
                method, signal, cache: "no-store", credentials: "omit", redirect: "error",
                headers: {
                    Accept: "application/json, application/problem+json",
                    Authorization: "Bearer " + authorization,
                },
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
            throw new ControlError(response.status, problem?.title, problem?.requestId);
        }

        try {
            return await response.json();
        } catch (error) {
            if (signal?.aborted) throw error;
            throw new ControlError(0, "Control вернул нечитаемый ответ");
        }
    }

    return {
        hasSession: () => bearer !== "",
        signOut: () => { bearer = ""; },
        async signIn(token, signal) {
            await request("/scenarios", {signal, authorization: token, signingIn: true});
            signal.throwIfAborted();
            bearer = token;
        },
        trials: (limit, offset, signal) => request("/trials?" + new URLSearchParams({limit, offset}), {signal}),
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
