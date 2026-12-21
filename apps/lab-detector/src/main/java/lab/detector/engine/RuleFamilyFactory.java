package lab.detector.engine;

/** Creates a fresh rule family for each analysis snapshot. */
@FunctionalInterface
interface RuleFamilyFactory {
    RuleFamily create();
}
