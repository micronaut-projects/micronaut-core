# The class of a bean whose module cannot be imported (PythonPoolWarmUpTest): the warm-up of a pre-started
# context leaves it to its first use and imports the other classes regardless. Each attempt to import it is
# counted in a module of its own, which a failed import leaves in place.
import WarmUpAttempts

WarmUpAttempts.broken += 1
raise RuntimeError("WarmUpBroken refuses to load")
