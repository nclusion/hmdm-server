// Run from the repository root with server/webtarget/node/node server/src/test/js/push-dialogs.test.js
const assert = require('assert');
const fs = require('fs');
const vm = require('vm');

const entries = {};
const capture = [];
const angularModule = {
    controller(name, fn) { entries[name] = fn; return this; },
    factory(name, fn) { entries[name] = fn; return this; },
    run() { return this; },
    config() { return this; },
    directive() { return this; },
    filter() { return this; }
};
const context = vm.createContext({
    angular: {module: () => angularModule},
    document: {localization: {en_US: {'error.internal.server': 'Localized error'}}},
    console: new Proxy({}, {get: (_, level) => (...args) => capture.push([level, ...args])})
});
for (const file of ['server/src/main/webapp/app/shared/service/locale.service.js',
                    'plugins/push/src/main/webapp/push.module.js',
                    'plugins/messaging/src/main/webapp/messaging.module.js']) {
    vm.runInContext(fs.readFileSync(file, 'utf8'), context, {filename: file});
}

const locale = entries.localization(null, null, null, {isLoggedIn: () => false}, () => 'en_US');
for (const [controller, kind] of [['NewPushMessageController', 'Push message'], ['NewMessageController', 'message']]) {
    const scope = {};
    const service = {
        sendMessage(request) {
            const message = 'Attempt to send ' + kind + ' to wrong device number ' + request.deviceNumber;
            return {$promise: {then: callback => callback({status: 'ERROR', message})}};
        }
    };
    entries[controller](scope, null, null, {getAllConfigurations() {}}, {getAllGroups() {}},
        null, locale, service, {deviceLookupFormatter: value => value});
    scope.message.deviceNumber = 'synthetic-unknown';
    scope.message.message = 'synthetic-body';
    scope.send();
    assert.strictEqual(scope.errorMessage, 'Localized error');
    assert.deepStrictEqual(capture.pop(), ['warn', 'Missing server message translation']);
}
assert.strictEqual(capture.filter(line => JSON.stringify(line).includes('synthetic')).length, 0);
