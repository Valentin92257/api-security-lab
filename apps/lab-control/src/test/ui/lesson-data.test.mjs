import assert from "node:assert/strict";
import test from "node:test";
import {lessons} from "../../main/resources/static/ui/learning-data.js";
import {lessonContent, lessonParts} from "../../main/resources/static/ui/lesson-data.js";

test("gives every lesson a solvable set of tasks", () => {
    assert.deepEqual(Object.keys(lessonContent).sort(), lessons.map(lesson => lesson.family).sort());
    for (const [family, {task, missions, code, quiz}] of Object.entries(lessonContent)) {
        assert.ok(task && missions.length, family);
        assert.ok(code.lines[code.answer] && code.fix.length && code.why && code.wrong, family);
        assert.equal(quiz.options.filter(([, right]) => right).length, 1, family);
        assert.ok(quiz.options.every(([text, , note]) => text && note), family);
        assert.equal(new Set(lessonParts(family)).size, missions.length + 2, family);
    }
});
