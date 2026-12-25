class Main:

    @staticmethod
    def main(args):
        args[0].run()

    @staticmethod
    def fail(args):
        raise ValueError("the main method failed")
