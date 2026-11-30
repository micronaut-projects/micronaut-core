// What the tests of mocking put something in the place of: functions exported by names that are reserved words, and
// by the names the module that stands in declares for itself.
function get(): string {
    return "get";
}

function remove(): string {
    return "delete";
}

function exported(): string {
    return "exported";
}

export { get, remove as delete, exported as __micronautExport0 };
