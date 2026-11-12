// The vitest module imports Vite's module runner for one class, which it hands on to whoever configures a pool.
// Nothing here runs modules through Vite, so the class is empty.
export class EvaluatedModules {
    idToModuleMap = new Map();
    fileToModulesMap = new Map();
    urlToIdModuleMap = new Map();
}
