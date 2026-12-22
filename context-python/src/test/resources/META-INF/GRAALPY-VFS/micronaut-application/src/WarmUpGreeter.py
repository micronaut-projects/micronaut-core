# The class of a bean of the application (PythonPoolWarmUpTest): a pre-started pooled context imports its
# module before the context is first borrowed. The module imports standard library modules an application
# typically uses, so that importing it costs what importing a small application does.
import csv
import dataclasses
import datetime
import decimal
import email.message
import enum
import fractions
import json
import logging
import statistics
import typing
import urllib.parse
import uuid
import xml.etree.ElementTree


class WarmUpGreeter:
    # instances created in this context: the warm-up imports the module, it creates no instance
    created = 0

    def __init__(self):
        WarmUpGreeter.created += 1

    def greet(self, name):
        return "Hello " + name
