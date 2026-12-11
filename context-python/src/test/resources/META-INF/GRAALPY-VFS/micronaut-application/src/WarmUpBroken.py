# The class of a bean whose module cannot be imported (PythonPoolWarmUpTest): the warm-up of a pre-started
# context leaves it to its first use and imports the other classes regardless.
raise RuntimeError("WarmUpBroken refuses to load")
