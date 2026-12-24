const prefix = "lab.";

function read(key, fallback) {
    try {
        return JSON.parse(localStorage.getItem(prefix + key)) ?? fallback;
    } catch {
        return fallback;
    }
}

function write(key, value) {
    try {
        localStorage.setItem(prefix + key, JSON.stringify(value));
    } catch {
        return;
    }
}

export function lessonProgress(family) {
    const saved = read("lesson." + family, []);
    return new Set(Array.isArray(saved) ? saved : []);
}

export function completeLessonPart(family, part) {
    const done = lessonProgress(family);
    done.add(part);
    write("lesson." + family, [...done]);
    return done;
}

export function reviewedCases(scope) {
    const saved = read("reviewed." + scope, []);
    return new Set(Array.isArray(saved) ? saved : []);
}

export function markReviewed(scope, caseId) {
    const done = reviewedCases(scope);
    done.add(caseId);
    write("reviewed." + scope, [...done]);
    return done;
}
