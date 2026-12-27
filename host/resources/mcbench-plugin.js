// Host adapter for trusted, project-local readers. Each file gets its own engine.
var plugin = (function (host) {
    "use strict";
    function reader(fn) {
        if (typeof fn !== "function") throw new TypeError("Expected a reader function");
        return fn;
    }
    function json(value) {
        return value == null ? null : host.json(JSON.stringify(value));
    }
    return Object.freeze({
        client: host.isClient(),
        screen: function (id, fn) {
            reader(fn);
            host.screen(id, function (screen, view) {
                fn(screen, {
                    describe: function (data) { view.describe(json(data)); },
                    truncate: function () { view.truncate(); },
                    add: function (kind, label, x, y, width, height, enabled, data) {
                        view.add(kind, label, x, y, width, height, enabled, json(data));
                    }
                });
            });
        },
        hud: function (id, fn) {
            reader(fn);
            host.hud(id, function () { return json(fn()); });
        },
        block: function (id, fn, sided) {
            reader(fn);
            host.block(id, Boolean(sided), function (block, face) { return json(fn(block, face)); });
        },
        recipe: function (id, className, outcomes, inputs) {
            if (outcomes == null && inputs == null) throw new TypeError("Missing recipe reader");
            if (outcomes != null) reader(outcomes);
            if (inputs != null) reader(inputs);
            host.recipe(id, className, function (recipe, stacks) {
                if (outcomes == null) return null;
                return json(outcomes(recipe, function (stack) { return JSON.parse(String(stacks.read(stack))); }));
            }, inputs == null ? null : function (recipe) {
                var slots = inputs(recipe);
                if (slots == null) return null;
                if (!Array.isArray(slots) || slots.length > 128) throw new TypeError("Expected up to 128 ingredient slots");
                var result = new java.util.ArrayList();
                slots.forEach(function (slot) {
                    result.add(host.slot(slot.ingredient, json(slot.attributes)));
                });
                return result;
            });
        }
    });
})(__mcbench);
