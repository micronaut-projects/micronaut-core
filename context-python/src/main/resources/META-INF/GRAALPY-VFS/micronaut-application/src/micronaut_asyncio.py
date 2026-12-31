# Copyright 2017-2026 original authors
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
# https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

"""Micronaut-managed asyncio runtime for Python bridge methods.

This module is framework runtime code loaded from the GraalPy virtual file
system by :class:`PythonAsyncioRuntime`. It intentionally implements a narrow
asyncio event loop instead of delegating to a selector loop: Micronaut owns the
request-processing thread, and Netty owns the event loop that drives HTTP I/O.
The classes below translate Python asyncio scheduling, timers and Java
``CompletionStage`` bridging into operations that can be driven by a
Micronaut-provided Java event-loop facade; stream and datagram transports are
the Java objects that facade creates.

Maintainer notes:
* Keep Java host calls small and explicit. Public Python behavior should look
  like normal asyncio, but the implementation must avoid blocking a Netty event
  loop.
* Prefer adding support behind capability checks on ``self._java_loop``;
  ``micronaut-context-python-netty`` provides the Netty-native factories and a
  loop without them raises ``NotImplementedError``.
* Do not expose raw Netty channels or handlers from this module. Java transport
  facades provide stable socket-like extras for Python callers.
* Keep unsupported APIs deterministic. Raising ``NotImplementedError`` is
  preferable to silently taking a blocking or semantically incomplete path.

Implementation map:
* ``_MicronautAsyncioHandle`` and ``_MicronautAsyncioTimerHandle`` preserve
  asyncio callback/timer cancellation state while Java owns execution timing.
* ``_MicronautNettyTransport`` and ``_MicronautNettyDatagramTransport`` are
  the ``asyncio.Transport`` objects protocols see: thin Python classes over the
  Java transports the Netty event loop creates for every address family, so
  keyword arguments (``set_write_buffer_limits(high=...)``, ``sendto(data,
  addr=...)``) and ``isinstance`` checks work. A Python socket cannot be
  adopted, so ``sock=`` arguments raise ``NotImplementedError``. The
  ``sock_*`` coroutines drive a caller-supplied non-blocking socket from the
  loop by retrying.
* ``_MicronautNettyServer`` adapts Java's Netty server facade to the Python
  ``asyncio.Server`` contract without exposing Netty implementation objects.
* ``_MicronautAsyncioEventLoop`` is the central event-loop adapter over the
  Java/Netty capabilities.
* The ``__micronaut_*`` functions at the bottom are the stable Java entry
  points used by ``PythonAsyncioRuntime``.
"""

import asyncio
import collections
import math
import contextvars
import errno
import inspect
import os
import select
import socket
import ssl as _micronaut_ssl
import sys
import threading
import traceback
import _thread
import java

from asyncio import events
from asyncio import futures
from asyncio import tasks

class _PerThreadAttributes:
    """Per-thread attribute storage that lives and dies with this context.

    asyncio keeps its running loop, and the default policy its current loop, in ``threading.local``
    objects. GraalPy stores those in a Java ``ThreadLocal`` of the calling thread, so an entry made
    from a long-lived thread (a Netty event loop, a request thread, a test worker) keeps a closed
    context reachable through the thread. A dict keyed by thread ident is released with the context.
    """

    def __init__(self, **defaults):
        object.__setattr__(self, "_defaults", defaults)
        object.__setattr__(self, "_by_thread", {})

    def __getattr__(self, name):
        by_thread = object.__getattribute__(self, "_by_thread")
        defaults = object.__getattribute__(self, "_defaults")
        values = by_thread.get(threading.get_ident())
        if values is not None and name in values:
            return values[name]
        if name in defaults:
            return defaults[name]
        raise AttributeError(name)

    def __setattr__(self, name, value):
        by_thread = object.__getattribute__(self, "_by_thread")
        defaults = object.__getattribute__(self, "_defaults")
        ident = threading.get_ident()
        values = by_thread.get(ident)
        if value == defaults.get(name, _UNSET):
            # back to the default: the thread's entry is dropped, not kept
            if values is not None:
                values.pop(name, None)
                if not values:
                    by_thread.pop(ident, None)
            return
        if values is None:
            values = by_thread[ident] = {}
        values[name] = value


_UNSET = object()

# asyncio's running-loop holder and the default policy's loop storage, without threading.local
events._running_loop = _PerThreadAttributes(loop_pid=(None, None))
_policy_local = getattr(asyncio.get_event_loop_policy(), "_local", None)
if _policy_local is not None:
    asyncio.get_event_loop_policy()._local = _PerThreadAttributes(_loop=None, _set_called=False)


class MicronautJavaException(RuntimeError):
    """Python exception storing a Java ``Throwable`` that failed an asyncio future.

    GraalPy cannot attach a traceback to a foreign exception, which is what
    ``asyncio.Future.set_exception`` and ``Future.result`` do with a stored
    exception. Java failures are therefore stored behind this Python exception:
    ``Future.exception()`` returns it, with the Java exception as
    ``java_exception``. Awaiting the future, or calling ``result()``, raises the
    Java exception itself, so ``except HttpClientResponseException`` handles an
    awaited call exactly as it handles the blocking one. The bridge unwraps
    ``java_exception`` when the failure crosses back into Java, so the original
    Java exception type is preserved end to end.
    """

    def __init__(self, java_exception):
        super().__init__(str(java_exception))
        self.java_exception = java_exception


class _MicronautJavaLoopException(MicronautJavaException):
    """A Java failure of an asyncio API of the loop itself (``create_server``, ``connect_accepted_socket``):
    raised as this Python exception, which asyncio code handles with ``except Exception``, rather than
    as the Java exception an awaited Java value raises."""


_AsyncioRuntime = java.type("io.micronaut.context.python.PythonAsyncioRuntime")


def _report_loop_error(text):
    """Log an event-loop error through Micronaut's logger, falling back to stderr."""
    try:
        _AsyncioRuntime.reportLoopError(text)
    except BaseException:
        print(text, file=sys.stderr)


class MicronautJavaOSError(OSError):
    """A Java I/O failure as the ``OSError`` asyncio code handles; ``java_exception`` is the Java throwable."""

    def __init__(self, java_exception):
        super().__init__(str(java_exception))
        self.java_exception = java_exception


class MicronautJavaConnectionRefused(ConnectionRefusedError):
    def __init__(self, java_exception):
        super().__init__(str(java_exception))
        self.java_exception = java_exception


class MicronautJavaTimeout(TimeoutError):
    def __init__(self, java_exception):
        super().__init__(str(java_exception))
        self.java_exception = java_exception


class MicronautJavaAddressError(socket.gaierror):
    def __init__(self, java_exception):
        super().__init__(socket.EAI_NONAME, str(java_exception))
        self.java_exception = java_exception


# the longest timer delay a Java long of nanoseconds holds, with room for Netty's deadline arithmetic
_MAX_DELAY_NANOS = 1 << 62

# what a NotImplementedError of an unsupported executor or subprocess API tells the caller to use instead
_USE_DEFAULT_EXECUTOR = "use loop.run_in_executor(None, ...), which runs the call on Micronaut's io executor"
_USE_BLOCKING_SUBPROCESS = ("call the blocking subprocess API (subprocess.run, subprocess.check_output) "
                            "through loop.run_in_executor(None, ...) instead")

_TIMEOUT_FAILURES = (
    "io.netty.channel.ConnectTimeoutException",
    "io.netty.handler.ssl.SslHandshakeTimeoutException",
    "io.netty.resolver.dns.DnsNameResolverTimeoutException",
    "java.net.SocketTimeoutException",
    "java.util.concurrent.TimeoutException",
)


def _java_class_names(throwable):
    """The class names of a Java throwable and its superclasses, most specific first."""
    names = []
    try:
        java_class = throwable.getClass()
        while java_class is not None:
            names.append(java_class.getName())
            java_class = java_class.getSuperclass()
    except Exception:
        pass
    return names


def _java_failure_type(throwable):
    """The Python exception type for a Java throwable: networking failures become OSError subclasses.

    Timeouts are recognised before their broader parents (Netty's connect timeout is a
    ConnectException, its TLS handshake timeout an IOException).
    """
    names = _java_class_names(throwable)
    if any(name in _TIMEOUT_FAILURES for name in names):
        return MicronautJavaTimeout
    if "java.net.ConnectException" in names:
        return MicronautJavaConnectionRefused
    if "java.net.UnknownHostException" in names:
        return MicronautJavaAddressError
    if "java.io.IOException" in names:
        return MicronautJavaOSError
    return MicronautJavaException


def _is_java_failure(exception):
    return getattr(exception, "java_exception", None) is not None


_JavaCompletionException = java.type("java.util.concurrent.CompletionException")


def _micronaut_java_failure(throwable, generic_type=MicronautJavaException):
    # a stage completed by a function that threw reports the exception wrapped: the await raises what
    # was thrown, as the blocking call would
    while isinstance(throwable, _JavaCompletionException) and throwable.getCause() is not None:
        throwable = throwable.getCause()
    failure_type = _java_failure_type(throwable)
    if failure_type is MicronautJavaException:
        failure_type = generic_type
    failure = failure_type(throwable)
    try:
        failure.__cause__ = throwable
    except Exception:
        pass
    return failure


_JavaThrowable = java.type("java.lang.Throwable")


def _is_java_throwable(value):
    return java.is_object(value) and isinstance(value, _JavaThrowable)


def _micronaut_raisable(failure):
    """The exception to raise for a stored failure: the Java throwable behind a generic Java failure.

    A generic Java failure is raised as the Java exception, which ``except JavaType`` or
    ``except Exception`` matches when the throwable is a Java ``Exception`` (while Java ``Error``
    stays ``BaseException``). Networking failures keep the ``OSError`` subclasses asyncio code
    expects.
    """
    if type(failure) is MicronautJavaException:
        return failure.java_exception
    return failure


# asyncio stores a failure with its traceback and re-raises it with that traceback, neither of which
# GraalPy can do for a Java exception, and GraalPy cannot throw one into a coroutine either (which a
# task does with the failure of the future it waited for). Every future of this context therefore stores
# a Java exception behind a MicronautJavaException (a Java call that threw inside a task, an awaited
# failure re-raised as itself and left uncaught), ``result()`` raises that wrapper, and ``await`` raises
# the Java exception again inside the awaiting coroutine.
_future_set_exception = futures.Future.set_exception


def _micronaut_future_set_exception(self, exception):
    if _is_java_throwable(exception):
        exception = _micronaut_java_failure(exception)
    _future_set_exception(self, exception)


def _micronaut_future_await(self):
    if not self.done():
        self._asyncio_future_blocking = True
        try:
            yield self  # this tells Task to wait for completion
        except MicronautJavaException as failure:
            # the task throws the failure of this future into the coroutine at this point
            raisable = _micronaut_raisable(failure)
            if raisable is failure:
                raise
        else:
            raisable = None
        if raisable is not None:
            # raised outside the handler: the Java exception gets no implicit context
            raise raisable
    if not self.done():
        raise RuntimeError("await wasn't used with future")
    if self._exception is not None and not self.cancelled():
        raisable = _micronaut_raisable(self._exception)
        if raisable is not self._exception:
            self._Future__log_traceback = False
            raise raisable
    return self.result()  # May raise too.


futures.Future.set_exception = _micronaut_future_set_exception
futures.Future.__await__ = _micronaut_future_await
futures.Future.__iter__ = _micronaut_future_await

class _MicronautAsyncioHandle:
    """Minimal callback handle used by the Micronaut-managed event loop.

    The Java event-loop facade owns the actual scheduling. This object only
    stores Python callback state and cancellation state so callback execution
    keeps asyncio's expected ``Handle`` shape without depending on CPython's
    private selector-loop internals.
    """

    def __init__(self, callback, args, context=None):
        self._callback = callback
        self._args = args
        # as asyncio: a callback runs in the context of the code that scheduled it (a task passes its
        # own context, so the steps of a coroutine share one)
        self._context = contextvars.copy_context() if context is None else context
        self._cancelled = False

    def cancel(self):
        self._cancelled = True

    def cancelled(self):
        return self._cancelled

    def _run(self):
        if self._cancelled:
            return
        self._context.run(self._run_in_context)

    def _run_in_context(self):
        # the Java PropagatedContext of the task that owns this callback lives in its contextvars: it
        # is restored around the callback on the loop thread, so a coroutine step resumed by the
        # loop sees the context of its own task and not the context of whoever scheduled the step (a
        # task setting a shared Event, a Java thread completing an awaited stage)
        reactive_context = _micronaut_reactive_context.get()
        if reactive_context is None:
            self._callback(*self._args)
        else:
            reactive_context.run(self._invoke)

    def _invoke(self):
        self._callback(*self._args)

class _MicronautAsyncioTimerHandle(_MicronautAsyncioHandle):
    """Timer variant that can cancel the backing Java scheduled future.

    ``call_later`` and ``call_at`` schedule through ``PythonEventLoop`` on the
    Java side. Keeping the Java future here lets Python cancellation propagate
    immediately instead of waiting for a no-op callback to fire later.
    """

    def __init__(self, when, callback, args, context=None):
        super().__init__(callback, args, context)
        self._when = when
        self._scheduled_future = None

    def when(self):
        return self._when

    def cancel(self):
        super().cancel()
        if self._scheduled_future is not None:
            self._scheduled_future.cancel(False)

_ADDRESS_INFO = frozenset(("peername", "sockname"))


def _extra_info(java_transport, name, default):
    """The transport's extra info, an address as the tuple asyncio has: the caller cannot change it."""
    value = java_transport.get_extra_info(name, default)
    if name in _ADDRESS_INFO and value is not None and value is not default and not isinstance(value, str):
        return tuple(value)
    return value


class _MicronautNettyTransport(asyncio.Transport):
    """asyncio transport over the Java TCP/TLS/Unix transport created by the Netty event loop."""

    __slots__ = ("_java",)

    def __init__(self, java_transport):
        super().__init__()
        self._java = java_transport

    def get_extra_info(self, name, default=None):
        return _extra_info(self._java, name, default)

    def is_closing(self):
        return self._java.is_closing()

    def close(self):
        self._java.close()

    def abort(self):
        self._java.abort()

    def set_protocol(self, protocol):
        self._java.set_protocol(protocol)

    def get_protocol(self):
        return self._java.get_protocol()

    def is_reading(self):
        return self._java.is_reading()

    def pause_reading(self):
        self._java.pause_reading()

    def resume_reading(self):
        self._java.resume_reading()

    def set_write_buffer_limits(self, high=None, low=None):
        self._java.set_write_buffer_limits(high, low)

    def get_write_buffer_size(self):
        return self._java.get_write_buffer_size()

    def get_write_buffer_limits(self):
        return tuple(self._java.get_write_buffer_limits())

    def write(self, data):
        self._java.write(data)

    def writelines(self, list_of_data):
        self._java.writelines(list(list_of_data))

    def write_eof(self):
        self._java.write_eof()

    def can_write_eof(self):
        return self._java.can_write_eof()


class _MicronautNettyDatagramTransport(asyncio.DatagramTransport):
    """asyncio datagram transport over the Java UDP transport created by the Netty event loop."""

    __slots__ = ("_java",)

    def __init__(self, java_transport):
        super().__init__()
        self._java = java_transport

    def get_extra_info(self, name, default=None):
        return _extra_info(self._java, name, default)

    def is_closing(self):
        return self._java.is_closing()

    def close(self):
        self._java.close()

    def abort(self):
        self._java.abort()

    def set_protocol(self, protocol):
        self._java.set_protocol(protocol)

    def get_protocol(self):
        return self._java.get_protocol()

    def sendto(self, data, addr=None):
        if self.is_closing():
            return
        peer = self._java.get_extra_info("peername")
        if peer is None:
            if addr is None:
                raise ValueError("unconnected datagram transport requires an address")
        elif addr is not None and _normalized_address(addr) != _normalized_address(peer):
            raise ValueError(f"Invalid address: must be None or {_normalized_address(peer)}")
        self._java.sendto(data, addr)


def _normalized_address(address):
    """An address tuple as (host, port, flowinfo, scope_id): two IPv6 addresses differing only by scope differ."""
    host = str(address[0])
    port = int(address[1])
    flowinfo = int(address[2]) if len(address) > 2 and address[2] is not None else 0
    scope_id = int(address[3]) if len(address) > 3 and address[3] is not None else 0
    return (host, port, flowinfo, scope_id)


class _MicronautNettyServer:
    """Python facade over a Java Netty-backed asyncio server.

    The Java object owns the channel and graceful close future. This facade
    adapts that object to Python's ``asyncio.Server`` shape while preserving the
    invariant that no raw Netty channel leaks into application code.
    """

    def __init__(self, loop, java_servers):
        self._loop = loop
        self._java_servers = list(java_servers)
        self._closed = False
        self._serving_forever = None

    @property
    def sockets(self):
        if self._closed:
            return []
        return [server_socket for java_server in self._java_servers for server_socket in java_server.sockets()]

    def get_loop(self):
        return self._loop

    async def start_serving(self):
        # a coroutine, as on asyncio.Server: ``await server.start_serving()``
        for java_server in self._java_servers:
            java_server.startServing()

    async def serve_forever(self):
        if self._serving_forever is not None:
            raise RuntimeError(f"server {self!r} is already being awaited on serve_forever()")
        if self._closed:
            raise RuntimeError(f"server {self!r} is closed")
        # the future close() cancels: serve_forever() then raises CancelledError, as asyncio.Server does
        self._serving_forever = self._loop.create_future()
        try:
            await self.start_serving()
            await self._serving_forever
        except asyncio.CancelledError:
            # cancelled from outside or by close(): the server is closed either way
            self.close()
            await self.wait_closed()
            raise
        finally:
            self._serving_forever = None

    def close(self):
        self._closed = True
        for java_server in self._java_servers:
            java_server.close()
        serving_forever = self._serving_forever
        if serving_forever is not None and not serving_forever.done():
            serving_forever.cancel()

    async def wait_closed(self):
        for java_server in self._java_servers:
            await self._loop._completion_stage_to_future(java_server.waitClosed())

    def is_serving(self):
        return not self._closed and all(java_server.isServing() for java_server in self._java_servers)

    async def __aenter__(self):
        return self

    async def __aexit__(self, *exc):
        self.close()
        await self.wait_closed()

class _MicronautAsyncioEventLoop(asyncio.AbstractEventLoop):
    """Asyncio event loop driven by a Micronaut ``PythonEventLoop`` facade.

    This is not a general-purpose selector loop. It is a bridge that lets
    coroutine code use the subset of asyncio that Micronaut can safely drive
    from Java. Methods are grouped into scheduling, future/task creation,
    executor handoff, networking, socket helpers, and deterministic unsupported
    APIs. Networking operations take the Netty path through the factory methods
    of ``self._java_loop`` for every address family; a loop without them, or a
    caller-supplied Python socket, raises ``NotImplementedError``.
    """

    def __init__(self, java_loop, time_unit, executor_adapter=None):
        self._java_loop = java_loop
        self._time_unit = time_unit
        self._executor_adapter = executor_adapter
        self._closed = False
        self._debug = False
        self._exception_handler = None
        self._ready = collections.deque()
        self._drain_scheduled = False
        # reentrant: a Java loop may run the drain it is handed on the dispatching thread
        self._schedule_lock = threading.RLock()

    def _run_handle(self, handle):
        old_loop = events._get_running_loop()
        events._set_running_loop(self)
        try:
            handle._run()
        except BaseException as exc:
            self.call_exception_handler({"message": "Exception in Micronaut asyncio callback", "exception": exc, "handle": handle})
        finally:
            events._set_running_loop(old_loop)

    def _drain_ready(self):
        # the handles ready now run in this turn; one they queue runs in a drain of its own, next turn
        with self._schedule_lock:
            batch = list(self._ready)
            self._ready.clear()
            self._drain_scheduled = False
        if not batch:
            return
        old_loop = events._get_running_loop()
        events._set_running_loop(self)
        try:
            for handle in batch:
                if handle._cancelled:
                    continue
                try:
                    handle._run()
                except BaseException as exc:
                    self.call_exception_handler({"message": "Exception in Micronaut asyncio callback", "exception": exc, "handle": handle})
        finally:
            events._set_running_loop(old_loop)

    def run_forever(self):
        raise RuntimeError("Micronaut-managed asyncio loops are driven by the Netty EventLoop")

    def run_until_complete(self, future):
        raise RuntimeError("Micronaut-managed asyncio loops cannot be blocked with run_until_complete")

    def stop(self):
        raise RuntimeError("Micronaut-managed asyncio loops are driven by the Netty EventLoop and cannot be stopped")

    def is_running(self):
        return True

    def is_closed(self):
        return False

    def close(self):
        # asyncio refuses to close a running loop; this loop runs as long as its Netty event loop
        raise RuntimeError("Cannot close a running event loop")

    def time(self):
        return self._java_loop.time()

    def call_soon(self, callback, *args, context=None):
        self._check_closed()
        handle = _MicronautAsyncioHandle(callback, args, context)
        with self._schedule_lock:
            self._ready.append(handle)
            if self._drain_scheduled:
                return handle
            self._drain_scheduled = True
            # dispatched under the lock: a caller on another thread joins a drain the Java loop accepted
            # or dispatches one of its own, so no queued handle is left without a drain, and the handle
            # of a call the Java loop refused is taken back, never to run in a later drain
            try:
                # executeCallback runs the Python callable inside an execution frame of this context
                self._java_loop.executeCallback(self._drain_ready)
            except BaseException:
                self._drain_scheduled = False
                try:
                    self._ready.remove(handle)
                except ValueError:
                    pass
                raise
        return handle

    def call_soon_threadsafe(self, callback, *args, context=None):
        return self.call_soon(callback, *args, context=context)

    def call_later(self, delay, callback, *args, context=None):
        return self._schedule_timer(self.time() + delay, max(0.0, delay), callback, *args, context=context)

    def call_at(self, when, callback, *args, context=None):
        return self._schedule_timer(when, max(0.0, when - self.time()), callback, *args, context=context)

    def _schedule_timer(self, when, delay, callback, *args, context=None):
        self._check_closed()
        handle = _MicronautAsyncioTimerHandle(when, callback, args, context)
        if math.isinf(delay):
            # CPython accepts an infinite delay: the timer is never due, and cancelling it does nothing
            return handle
        # a delay beyond a Java long of nanoseconds (about 292 years) is as good as never: Netty clamps
        # its deadline, but the conversion here must not overflow first (1e300 s in nanoseconds is inf)
        nanos = int(min(delay * 1000000000, _MAX_DELAY_NANOS))
        handle._scheduled_future = self._java_loop.scheduleCallback(lambda: self._run_handle(handle), nanos, self._time_unit)
        return handle

    def create_future(self):
        return futures.Future(loop=self)

    def create_task(self, coro, *, name=None, context=None, eager_start=None, **kwargs):
        if eager_start is not None:
            raise NotImplementedError("asyncio eager task execution is not supported by the Micronaut Netty event loop")
        if kwargs:
            unsupported = ", ".join(sorted(kwargs))
            raise NotImplementedError(f"asyncio task keyword arguments are not supported by the Micronaut Netty event loop: {unsupported}")
        return tasks.Task(coro, loop=self, name=name, context=context)

    def get_debug(self):
        return self._debug

    def set_debug(self, enabled):
        self._debug = bool(enabled)

    def get_exception_handler(self):
        return self._exception_handler

    def set_exception_handler(self, handler):
        self._exception_handler = handler

    def default_exception_handler(self, context):
        """Report a callback failure the way asyncio does: log it, do not propagate it into Netty."""
        message = context.get("message") or "Unhandled exception in event loop"
        exception = context.get("exception")
        lines = [message]
        for key in sorted(context):
            if key in ("message", "exception"):
                continue
            lines.append(f"{key}: {context[key]!r}")
        if exception is not None:
            lines.append("".join(traceback.format_exception(type(exception), exception, exception.__traceback__)).rstrip())
        _report_loop_error("\n".join(lines))

    def call_exception_handler(self, context):
        if self._exception_handler is None:
            try:
                self.default_exception_handler(context)
            except BaseException as failure:
                _report_loop_error(f"Exception in default exception handler: {failure!r}")
            return
        try:
            self._exception_handler(self, context)
        except BaseException as failure:
            # a failing custom handler is reported through the default one, as asyncio does
            try:
                self.default_exception_handler({
                    "message": "Unhandled error in exception handler",
                    "exception": failure,
                    "context": context,
                })
            except BaseException as nested:
                _report_loop_error(f"Exception in default exception handler: {nested!r}")

    async def shutdown_asyncgens(self):
        # Async generators are finalised by the garbage collector: the loop keeps no registry of them.
        pass

    async def shutdown_default_executor(self, timeout=None):
        # The blocking executor belongs to Micronaut and outlives the loop; there is nothing to shut down.
        pass

    def _check_closed(self):
        if self._closed:
            raise RuntimeError("Event loop is closed")

    def _unsupported(self, name, instead=None):
        message = f"asyncio event-loop API [{name}] is not supported by the Micronaut Netty event loop"
        if instead is not None:
            message += f": {instead}"
        raise NotImplementedError(message)

    @staticmethod
    def _host_of(address):
        """The host of an address tuple; an IPv6 scope id (the fourth element) is kept as host%scope."""
        host = address[0]
        if len(address) >= 4 and address[3]:
            return f"{host}%{address[3]}"
        return host

    @staticmethod
    def _address_family(family, python_name):
        """The address family name the Java loop filters resolved addresses by."""
        if family in (0, socket.AF_UNSPEC):
            return ""
        if family == socket.AF_INET:
            return "inet"
        if family == socket.AF_INET6:
            return "inet6"
        raise NotImplementedError(f"asyncio event-loop API [{python_name}] does not support address family {family!r} on the Micronaut Netty event loop")

    def _netty_factory(self, java_name, python_name):
        """The Java factory behind an asyncio API, or NotImplementedError for a loop without it."""
        factory = getattr(self._java_loop, java_name, None)
        if factory is None:
            self._unsupported(python_name)
        return factory

    @staticmethod
    def _has_ssl(ssl):
        # an empty mapping still asks for TLS with defaults; only None and False mean plaintext
        return ssl is not None and ssl is not False

    @classmethod
    def _check_ssl_timeouts(cls, ssl, ssl_handshake_timeout, ssl_shutdown_timeout, server_hostname=None):
        if not cls._has_ssl(ssl):
            if server_hostname is not None:
                raise ValueError("server_hostname is only meaningful with ssl")
            if ssl_handshake_timeout is not None:
                raise ValueError("ssl_handshake_timeout is only meaningful with ssl")
            if ssl_shutdown_timeout is not None:
                raise ValueError("ssl_shutdown_timeout is only meaningful with ssl")
            return
        for name, timeout in (("ssl_handshake_timeout", ssl_handshake_timeout), ("ssl_shutdown_timeout", ssl_shutdown_timeout)):
            if timeout is None:
                continue
            # as asyncio: a positive, finite number of seconds
            if isinstance(timeout, bool) or not isinstance(timeout, (int, float)) or not math.isfinite(timeout) or timeout <= 0:
                raise ValueError(f"{name} should be a positive number, got {timeout!r}")

    def _check_ssl(self, ssl):
        if isinstance(ssl, _micronaut_ssl.SSLContext):
            raise NotImplementedError("Python ssl.SSLContext is not supported by the Micronaut Netty asyncio event loop. Use ssl=True or an ssl={...} mapping.")

    def _java_ssl(self, ssl):
        """Convert the supported Python TLS mapping into Java collections.

        The Java side understands ``True`` and a constrained ``dict`` shape.
        A Python ``ssl.SSLContext`` is deliberately rejected in ``_check_ssl``
        because inspecting GraalPy SSL internals would couple this bridge to
        implementation details outside Micronaut's control.
        """

        self._check_ssl(ssl)
        if isinstance(ssl, dict):
            HashMap = java.type("java.util.HashMap")
            ArrayList = java.type("java.util.ArrayList")
            java_ssl = HashMap()
            for key, value in ssl.items():
                if isinstance(value, (list, tuple)):
                    java_value = ArrayList()
                    for item in value:
                        java_value.add(item)
                else:
                    java_value = value
                java_ssl.put(key, java_value)
            return java_ssl
        return ssl

    def _completion_stage_to_future(self, stage):
        """Adapt a Java ``CompletionStage`` returned by a facade to asyncio."""

        future = self.create_future()
        if hasattr(stage, "cancel"):
            future.add_done_callback(lambda completed: stage.cancel(False) if completed.cancelled() else None)
        def complete(value, throwable):
            # runs on the loop, inside an execution frame of this context (see completeOnLoop)
            if future.cancelled():
                return
            if throwable is None:
                future.set_result(value)
            else:
                future.set_exception(_micronaut_java_failure(throwable, _MicronautJavaLoopException))
        _AsyncioRuntime.completeOnLoop(stage, self._java_loop, complete)
        return future

    def run_in_executor(self, executor, func, *args):
        self._check_closed()
        if executor is not None:
            self._unsupported("run_in_executor with a custom executor", _USE_DEFAULT_EXECUTOR)
        if self._executor_adapter is None:
            self._unsupported("run_in_executor")
        future = self.create_future()
        self._executor_adapter.run(future, lambda: func(*args), self._java_loop)
        return future

    def _retry_socket_call(self, callback):
        """Retry a nonblocking socket operation from the managed event loop."""

        future = self.create_future()
        def attempt():
            if future.cancelled():
                return
            try:
                result = callback()
            except (BlockingIOError, InterruptedError):
                self.call_later(0.001, attempt)
            except BaseException as exc:
                future.set_exception(exc)
            else:
                future.set_result(result)
        self.call_soon(attempt)
        return future

    def _writable_socket(self, sock):
        """Raise until a nonblocking connect has completed successfully."""

        _, writable, _ = select.select([], [sock], [], 0)
        if not writable:
            raise BlockingIOError()
        error = sock.getsockopt(socket.SOL_SOCKET, socket.SO_ERROR)
        if error:
            raise OSError(error, os.strerror(error))

    async def getaddrinfo(self, host, port, *, family=0, type=0, proto=0, flags=0):
        return await self.run_in_executor(None, lambda: socket.getaddrinfo(host, port, family, type, proto, flags))

    async def getnameinfo(self, sockaddr, flags=0):
        return await self.run_in_executor(None, lambda: socket.getnameinfo(sockaddr, flags))

    @staticmethod
    def _numeric_host(host, flags):
        # the one getaddrinfo flag with a visible effect: with AI_NUMERICHOST every host that would
        # be resolved must already be a literal address, as getaddrinfo would insist
        if host is None or host == "" or not (flags & socket.AI_NUMERICHOST):
            return
        import ipaddress
        try:
            ipaddress.ip_address(host)
        except ValueError:
            raise socket.gaierror(socket.EAI_NONAME, f"Name or service not known: {host!r} is not a numeric host") from None

    async def create_connection(self, protocol_factory, host=None, port=None, *, ssl=None, family=0, proto=0, flags=0, sock=None, local_addr=None, server_hostname=None, ssl_handshake_timeout=None, ssl_shutdown_timeout=None, happy_eyeballs_delay=None, interleave=None, all_errors=False):
        # Netty resolves the host itself; the family argument narrows the resolved addresses the
        # way asyncio's getaddrinfo lookup would. proto, flags and all_errors have no Netty
        # equivalent and are accepted; the happy-eyeballs options are refused rather than ignored.
        self._check_ssl_timeouts(ssl, ssl_handshake_timeout, ssl_shutdown_timeout, server_hostname)
        ssl = self._java_ssl(ssl)
        if sock is not None:
            self._unsupported("create_connection(sock=...): the Netty event loop cannot adopt a Python socket")
        if happy_eyeballs_delay is not None or interleave is not None:
            self._unsupported("create_connection(happy_eyeballs_delay=..., interleave=...): the Netty event loop tries the resolved addresses one after the other")
        if proto not in (0, socket.IPPROTO_TCP):
            self._unsupported(f"create_connection(proto={proto!r}): the Netty event loop opens TCP connections")
        if host is None or port is None:
            raise ValueError("host and port are required")
        self._numeric_host(host, flags)
        if local_addr is not None:
            self._numeric_host(local_addr[0], flags)
        family_name = self._address_family(family, "create_connection")
        netty_factory = self._netty_factory("createConnection", "create_connection")
        local_host = None
        local_port = -1
        if local_addr is not None:
            local_host = self._host_of(local_addr)
            local_port = local_addr[1]
        try:
            connection = await self._completion_stage_to_future(netty_factory(protocol_factory, host, int(port), local_host, local_port, ssl, server_hostname, ssl_handshake_timeout, ssl_shutdown_timeout, family_name))
        except Exception as failure:
            if not _is_java_failure(failure):
                raise
            if all_errors:
                # every address was tried; the Java failure carries the earlier attempts as suppressed exceptions
                attempts = [_micronaut_java_failure(suppressed, _MicronautJavaLoopException) for suppressed in failure.java_exception.getSuppressed()]
                attempts.append(failure)
                raise ExceptionGroup("Multiple exceptions", attempts) from None
            raise
        return connection[0], connection[1]

    async def create_server(self, protocol_factory, host=None, port=None, *, family=socket.AF_UNSPEC, flags=socket.AI_PASSIVE, sock=None, backlog=100, ssl=None, reuse_address=None, reuse_port=None, keep_alive=None, ssl_handshake_timeout=None, ssl_shutdown_timeout=None, start_serving=True):
        self._check_ssl_timeouts(ssl, ssl_handshake_timeout, ssl_shutdown_timeout)
        ssl = self._java_ssl(ssl)
        if sock is not None:
            self._unsupported("create_server(sock=...): the Netty event loop cannot adopt a Python socket")
        if keep_alive is not None:
            self._unsupported("create_server(keep_alive=...)")
        family_name = self._address_family(family, "create_server")
        netty_factory = self._netty_factory("createServer", "create_server")
        # asyncio binds one listening socket per host; every host gets its own Netty server
        hosts = list(host) if isinstance(host, (list, tuple)) else [host]
        if not hosts:
            hosts = [None]
        # asyncio: an empty host means every interface, like None
        hosts = [None if one_host == "" else one_host for one_host in hosts]
        for one_host in hosts:
            self._numeric_host(one_host, flags)
        java_servers = []
        try:
            for one_host in hosts:
                java_servers.append(await self._completion_stage_to_future(netty_factory(protocol_factory, one_host, int(port or 0), int(backlog), reuse_address is not False, bool(reuse_port), bool(start_serving), ssl, ssl_handshake_timeout, ssl_shutdown_timeout, family_name)))
        except BaseException:
            for java_server in java_servers:
                java_server.close()
            raise
        return _MicronautNettyServer(self, java_servers)

    async def create_unix_connection(self, protocol_factory, path=None, *, ssl=None, sock=None, server_hostname=None, ssl_handshake_timeout=None, ssl_shutdown_timeout=None):
        self._check_ssl_timeouts(ssl, ssl_handshake_timeout, ssl_shutdown_timeout, server_hostname)
        ssl = self._java_ssl(ssl)
        if sock is not None:
            self._unsupported("create_unix_connection(sock=...): the Netty event loop cannot adopt a Python socket")
        if path is None:
            raise ValueError("path is required")
        netty_factory = self._netty_factory("createUnixConnection", "create_unix_connection")
        connection = await self._completion_stage_to_future(netty_factory(protocol_factory, str(path), ssl, server_hostname, ssl_handshake_timeout, ssl_shutdown_timeout))
        return connection[0], connection[1]

    async def create_unix_server(self, protocol_factory, path=None, *, sock=None, backlog=100, ssl=None, ssl_handshake_timeout=None, ssl_shutdown_timeout=None, start_serving=True):
        self._check_ssl_timeouts(ssl, ssl_handshake_timeout, ssl_shutdown_timeout)
        ssl = self._java_ssl(ssl)
        if sock is not None:
            self._unsupported("create_unix_server(sock=...): the Netty event loop cannot adopt a Python socket")
        if path is None:
            raise ValueError("path is required")
        netty_factory = self._netty_factory("createUnixServer", "create_unix_server")
        java_server = await self._completion_stage_to_future(netty_factory(protocol_factory, str(path), int(backlog), bool(start_serving), ssl, ssl_handshake_timeout, ssl_shutdown_timeout))
        return _MicronautNettyServer(self, [java_server])

    async def connect_accepted_socket(self, protocol_factory, sock, *, ssl=None, ssl_handshake_timeout=None, ssl_shutdown_timeout=None):
        self._check_ssl_timeouts(ssl, ssl_handshake_timeout, ssl_shutdown_timeout)
        ssl = self._java_ssl(ssl)
        netty_factory = self._netty_factory("connectAcceptedSocket", "connect_accepted_socket")
        connection = await self._completion_stage_to_future(netty_factory(protocol_factory, sock, ssl, ssl_handshake_timeout, ssl_shutdown_timeout))
        if connection is None:
            self._unsupported("connect_accepted_socket with a Python socket: only a channel accepted by the Netty event loop can be adopted")
        return connection[0], connection[1]

    async def create_datagram_endpoint(self, protocol_factory, local_addr=None, remote_addr=None, *, family=0, proto=0, flags=0, reuse_port=None, allow_broadcast=None, sock=None):
        if sock is not None:
            self._unsupported("create_datagram_endpoint(sock=...): the Netty event loop cannot adopt a Python socket")
        if proto not in (0, socket.IPPROTO_UDP):
            self._unsupported(f"create_datagram_endpoint(proto={proto})")
        if not (local_addr or remote_addr) and family in (0, socket.AF_UNSPEC):
            raise ValueError("unexpected address family")
        family_name = self._address_family(family, "create_datagram_endpoint")
        for address in (local_addr, remote_addr):
            if address is not None:
                self._numeric_host(address[0], flags)
        netty_factory = self._netty_factory("createDatagramEndpoint", "create_datagram_endpoint")
        local_host = None
        local_port = -1
        remote_host = None
        remote_port = -1
        if local_addr is not None:
            local_host = self._host_of(local_addr)
            local_port = local_addr[1]
        if remote_addr is not None:
            remote_host = self._host_of(remote_addr)
            remote_port = remote_addr[1]
        endpoint = await self._completion_stage_to_future(netty_factory(protocol_factory, local_host, local_port, remote_host, remote_port, bool(allow_broadcast), bool(reuse_port), family_name))
        return endpoint[0], endpoint[1]

    def sendfile(self, *args, **kwargs):
        self._unsupported("sendfile")

    def start_tls(self, *args, **kwargs):
        self._unsupported("start_tls")

    def add_reader(self, *args):
        self._unsupported("add_reader")

    def remove_reader(self, *args):
        self._unsupported("remove_reader")

    def add_writer(self, *args):
        self._unsupported("add_writer")

    def remove_writer(self, *args):
        self._unsupported("remove_writer")

    async def sock_recv(self, sock, n):
        return await self._retry_socket_call(lambda: sock.recv(n))

    async def sock_recv_into(self, sock, buf):
        return await self._retry_socket_call(lambda: sock.recv_into(buf))

    async def sock_recvfrom(self, sock, bufsize):
        return await self._retry_socket_call(lambda: sock.recvfrom(bufsize))

    async def sock_recvfrom_into(self, sock, buf, nbytes=0):
        if nbytes and nbytes > 0:
            return await self._retry_socket_call(lambda: sock.recvfrom_into(buf, nbytes))
        return await self._retry_socket_call(lambda: sock.recvfrom_into(buf))

    async def sock_sendall(self, sock, data):
        # counted in bytes: send() reports bytes, so a view of wider items (array('i')) is sliced as bytes
        view = memoryview(data)
        if view.itemsize != 1 or view.ndim != 1:
            view = view.cast("B")
        total_sent = 0
        while total_sent < len(view):
            remaining = view[total_sent:]
            sent = await self._retry_socket_call(lambda: sock.send(remaining))
            if sent == 0:
                raise RuntimeError("socket connection broken")
            total_sent += sent

    async def sock_sendto(self, sock, data, address):
        return await self._retry_socket_call(lambda: sock.sendto(data, address))

    async def sock_connect(self, sock, address):
        try:
            sock.connect(address)
            return None
        except (BlockingIOError, InterruptedError):
            pass
        except OSError as exc:
            if exc.errno not in (errno.EINPROGRESS, errno.EALREADY, errno.EWOULDBLOCK):
                raise
        return await self._retry_socket_call(lambda: self._writable_socket(sock))

    async def sock_accept(self, sock):
        conn, address = await self._retry_socket_call(lambda: sock.accept())
        conn.setblocking(False)
        return conn, address

    def subprocess_exec(self, *args, **kwargs):
        self._unsupported("subprocess_exec", _USE_BLOCKING_SUBPROCESS)

    def subprocess_shell(self, *args, **kwargs):
        self._unsupported("subprocess_shell", _USE_BLOCKING_SUBPROCESS)

_micronaut_asyncio_loops = {}

def __micronaut_netty_transport(java_transport):
    """Java entry point: the asyncio transport handed to ``connection_made`` for a stream channel."""
    return _MicronautNettyTransport(java_transport)


def __micronaut_netty_datagram_transport(java_transport):
    """Java entry point: the asyncio transport handed to ``connection_made`` for a datagram channel."""
    return _MicronautNettyDatagramTransport(java_transport)


def __micronaut_install_asyncio_event_loop(java_loop, time_unit, executor_adapter=None):
    """Install or update the Micronaut-managed loop for one Java event loop.

    Java ``PythonEventLoop`` instances are stable identity keys. Reusing the
    Python loop object preserves tasks/futures created during a request while
    still allowing the blocking executor adapter to be refreshed between
    bridge invocations.
    """

    loop = _micronaut_asyncio_loops.get(java_loop)
    if loop is None:
        loop = _MicronautAsyncioEventLoop(java_loop, time_unit, executor_adapter)
        _micronaut_asyncio_loops[java_loop] = loop
    else:
        loop._executor_adapter = executor_adapter
    return loop


class _CurrentLoopForCall:
    """Make the loop current (running loop and policy loop) for one host-driven call, then restore.

    The calling thread is a request or event-loop thread that outlives the call; leaving the loop
    installed on it would keep per-thread state for every thread that ever entered this context.
    """

    def __init__(self, loop):
        self._loop = loop

    def __enter__(self):
        local = asyncio.get_event_loop_policy()._local
        self._saved = (events._get_running_loop(), local._loop, local._set_called)
        asyncio.set_event_loop(self._loop)
        events._set_running_loop(self._loop)
        return self._loop

    def __exit__(self, *exc):
        running, policy_loop, set_called = self._saved
        events._set_running_loop(running)
        local = asyncio.get_event_loop_policy()._local
        local._loop = policy_loop
        local._set_called = set_called
        return False

class _WakeableSelector:
    """The selector of a loop without sockets: ``select`` waits for a wake-up or the timeout."""

    def __init__(self):
        self._wake = threading.Event()

    def select(self, timeout=None):
        if timeout is None or timeout > 0:
            self._wake.wait(timeout)
        # a wake-up arriving after the wait and before the clear is not lost: the callback that
        # caused it is already in the loop's ready queue, which the loop drains before it selects again
        self._wake.clear()
        return []

    def wake(self):
        self._wake.set()

    def close(self):
        pass

    def get_map(self):
        return {}


class _MicronautFallbackLoop(asyncio.base_events.BaseEventLoop):
    """A loop for driving a coroutine on the calling thread in a context without host socket access.

    asyncio's selector loop opens a socket pair for its self-pipe, which the emulated POSIX layer of
    an application context refuses; this loop waits on an event instead, so scheduled callbacks,
    timers, ``call_soon_threadsafe`` and executors work while asyncio's own networking does not.
    Subprocess transports need a selector to read the pipes of the child process, which the emulated
    POSIX layer refuses as well: they raise ``NotImplementedError`` saying what to use instead.
    """

    def __init__(self):
        super().__init__()
        self._selector = _WakeableSelector()

    def _process_events(self, event_list):
        pass

    def _write_to_self(self):
        self._selector.wake()

    def close(self):
        super().close()
        self._selector.close()

    # whether run_in_executor(None, ...) works on this loop, set by _new_fallback_loop: the blocking API it advises
    _default_executor_works = None

    # coroutines, as asyncio's: the caller gets the refusal when it awaits, so gather(..., return_exceptions=True)
    # receives it as a result
    async def subprocess_exec(self, *args, **kwargs):
        _fallback_unsupported("subprocess_exec", _NO_SUBPROCESS_SELECTOR, self._blocking_subprocess_advice())

    async def subprocess_shell(self, *args, **kwargs):
        _fallback_unsupported("subprocess_shell", _NO_SUBPROCESS_SELECTOR, self._blocking_subprocess_advice())

    def _blocking_subprocess_advice(self):
        works = self._default_executor_works
        return _USE_BLOCKING_SUBPROCESS if works is not None and works() else None


_NO_SUBPROCESS_SELECTOR = "the emulated POSIX layer of this GraalPy context cannot select on the pipes of a child process"


def _fallback_unsupported(name, reason, instead=None):
    message = f"asyncio event-loop API [{name}] is not supported without a Micronaut event loop: {reason}"
    if instead is not None:
        message += f"; {instead}"
    raise NotImplementedError(message)


# whether this context may start Python threads: None until a call that needs them asks
_python_threads_allowed = None


def _run_nothing():
    pass


def _start_thread_running_nothing():
    _thread.start_new_thread(_run_nothing, ())


def _can_start_python_threads():
    """Whether this context may start Python threads (an application context may not).

    A thread the context refuses fails with a Java exception that Python cannot catch and that skips the
    ``finally`` blocks it unwinds: started by an executor, it leaves the executor's locks and the running
    loop of the calling thread set, and every later coroutine on that thread hangs. Java asks once per
    context, by starting a thread that does nothing from a frame that holds no lock.
    """
    global _python_threads_allowed
    if _python_threads_allowed is None:
        _python_threads_allowed = bool(_AsyncioRuntime.canStartThreads(_start_thread_running_nothing))
    return _python_threads_allowed


_THREAD_STARTING_EXECUTORS = (
    ("concurrent.futures.thread", "ThreadPoolExecutor"),
    ("concurrent.futures.process", "ProcessPoolExecutor"),
)


def _starts_python_threads(executor):
    """Whether submitting to an executor starts Python threads, as the standard thread and process pools do.

    Read from the modules already imported: an executor of a module nobody imported cannot exist, and
    importing the process pool would import multiprocessing.
    """
    for module_name, class_name in _THREAD_STARTING_EXECUTORS:
        executor_type = getattr(sys.modules.get(module_name), class_name, None)
        if executor_type is not None and isinstance(executor, executor_type):
            return True
    return False


def _can_use_pidfd():
    """Whether asyncio watches a child process with a pidfd rather than with a thread (Linux)."""
    can_use_pidfd = getattr(getattr(asyncio, "unix_events", None), "can_use_pidfd", None)
    return can_use_pidfd is not None and can_use_pidfd()


def _new_fallback_loop(executor_adapter=None):
    """A Python loop for driving a coroutine on the calling thread, for a context without a Micronaut loop.

    The executor and subprocess APIs that would start a Python thread the context refuses raise
    ``NotImplementedError`` up front, as on the Micronaut loop, rather than fail uncatchably.
    """
    try:
        loop = asyncio.new_event_loop()
    except OSError:
        # io.UnsupportedOperation ("socket was excluded"): no socket pair for the self-pipe
        loop = _MicronautFallbackLoop()
    # the default executor of an asyncio loop starts Python threads, which an application context
    # refuses: run_in_executor(None, ...) uses Micronaut's blocking executor, as on the Micronaut loop
    blocking_executor = executor_adapter is not None and executor_adapter.isAvailable()
    run_in_executor = loop.run_in_executor

    def micronaut_run_in_executor(executor, func, *args):
        if executor is None and blocking_executor:
            if loop.is_closed():
                raise RuntimeError("Event loop is closed")
            future = loop.create_future()
            # no Java event loop: the worker completes the future through call_soon_threadsafe
            executor_adapter.run(future, lambda: func(*args), None)
            return future
        if executor is None:
            if not _can_start_python_threads():
                _fallback_unsupported("run_in_executor", "this GraalPy context does not allow Python threads and no Micronaut blocking executor is available")
        elif _starts_python_threads(executor) and not _can_start_python_threads():
            instead = _USE_DEFAULT_EXECUTOR if blocking_executor else None
            _fallback_unsupported(f"run_in_executor with a {type(executor).__name__}", "this GraalPy context does not allow the Python threads it starts", instead)
        return run_in_executor(executor, func, *args)

    loop.run_in_executor = micronaut_run_in_executor
    if isinstance(loop, _MicronautFallbackLoop):
        # without a blocking executor the default executor starts Python threads, which the context may refuse: the
        # advice counts on them only once a probe has found them allowed, so that reporting an unsupported API never
        # starts a thread itself
        loop._default_executor_works = lambda: blocking_executor or _python_threads_allowed is True
    else:
        # a selector loop watches a child process from a Python thread, unless it can use a pidfd
        for name in ("subprocess_exec", "subprocess_shell"):
            setattr(loop, name, _thread_checked_subprocess(name, getattr(loop, name), blocking_executor))
    return loop


def _thread_checked_subprocess(name, loop_method, blocking_executor):
    # a coroutine, as the method it wraps: the refusal reaches the caller when it awaits
    async def subprocess_api(*args, **kwargs):
        # a pidfd watches the child without a thread, so the call needs no probe
        if not _can_use_pidfd() and not _can_start_python_threads():
            # no Python threads, so run_in_executor(None, ...) works only on the blocking executor
            instead = _USE_BLOCKING_SUBPROCESS if blocking_executor else None
            _fallback_unsupported(name, "this GraalPy context does not allow the Python thread that watches the child process", instead)
        return await loop_method(*args, **kwargs)
    return subprocess_api


# The reactive context (``PythonReactiveContext``: the Reactor context and propagated context of the
# subscriber, or the propagated context of the caller of an eager coroutine) a Java bridge hands the
# coroutine it schedules. asyncio copies the variable into the task, so every ``await`` of the coroutine,
# and of the tasks it spawns, subscribes within that context, and every callback of the task restores
# its propagated context (``_MicronautAsyncioHandle._run_in_context``).
_micronaut_reactive_context = contextvars.ContextVar("micronaut_reactive_context", default=None)


def __micronaut_current_reactive_context():
    """The reactive context of the running coroutine, or ``None`` outside a Java-scheduled coroutine."""

    return _micronaut_reactive_context.get()


def __micronaut_asyncio_to_completion_stage(awaitable, java_future, exception_completer, java_loop, time_unit, executor_adapter=None, reactive_context=None):
    """Drive a Python awaitable and complete the Java bridge future.

    This is the main Java entry point used by ``PythonAsyncioRuntime``. It
    handles three cases:
    * Non-awaitable values complete the Java future immediately.
    * Micronaut-managed execution installs this module's event loop and creates
      an asyncio task on it.
    * Existing Python event-loop execution delegates to ``asyncio.ensure_future``.

    Cancellation is bidirectional where possible: Java cancellation schedules a
    Python task cancellation, and Python task cancellation cancels the Java
    future. Exceptions are routed through Java's ``ExceptionCompleter`` so the
    bridge keeps existing exception wrapping semantics.

    ``reactive_context`` is the reactive context of the subscriber (or the
    propagated context of the caller) that started the coroutine; the task
    copies it, the awaits of the coroutine subscribe within it and its steps run
    in its propagated context. Started from within a task, a coroutine without
    a Reactor context of its own inherits the one of that task (a nested
    coroutine started eagerly by a Java method awaited in a transaction).
    """

    if not inspect.isawaitable(awaitable):
        java_future.complete(awaitable)
        return java_future
    if reactive_context is None:
        # the task copies the current context, the enclosing task's if any
        return _micronaut_schedule_awaitable(awaitable, java_future, exception_completer, java_loop, time_unit, executor_adapter)
    enclosing = _micronaut_reactive_context.get()
    if enclosing is not None:
        reactive_context = reactive_context.inheriting(enclosing)
    token = _micronaut_reactive_context.set(reactive_context)
    try:
        return _micronaut_schedule_awaitable(awaitable, java_future, exception_completer, java_loop, time_unit, executor_adapter)
    finally:
        _micronaut_reactive_context.reset(token)


def _micronaut_schedule_awaitable(awaitable, java_future, exception_completer, java_loop, time_unit, executor_adapter):
    if java_loop is not None:
        loop = __micronaut_install_asyncio_event_loop(java_loop, time_unit, executor_adapter)
        with _CurrentLoopForCall(loop):
            task = loop.create_task(awaitable)
        # the cancelling thread runs no guest code: Java queues the cancel on the loop, in a frame
        java_future.cancelOnLoop(java_loop, lambda: loop._run_handle(_MicronautAsyncioHandle(task.cancel, ())))
        def done(completed):
            try:
                if completed.cancelled():
                    java_future.cancel(False)
                    return
                exception = completed.exception()
                if exception is not None:
                    exception_completer.completeExceptionally(java_future, exception)
                    return
                java_future.complete(completed.result())
            except BaseException as exc:
                exception_completer.completeExceptionally(java_future, exc.__class__.__name__, "".join(traceback.format_exception(exc)))
        task.add_done_callback(done)
        return java_future
    try:
        loop = asyncio.get_running_loop()
    except RuntimeError:
        # No Micronaut event loop and no running Python loop: drive the awaitable to completion on the
        # current thread. The outcome is read from the future rather than from run_until_complete so
        # a Java exception raised inside the coroutine is not re-raised through Future.result, which
        # GraalPy cannot do for foreign exceptions.
        try:
            fallback_loop = _new_fallback_loop(executor_adapter)
            try:
                completed = asyncio.ensure_future(awaitable, loop=fallback_loop)
                # the loop runs on a worker when the caller is a non-blocking thread: a cancel of the
                # Java future must reach the coroutine, which otherwise keeps its pooled context until
                # it ends by itself
                java_future.cancelInContext(lambda: fallback_loop.call_soon_threadsafe(completed.cancel))
                try:
                    fallback_loop.run_until_complete(completed)
                except BaseException:
                    pass
                if completed.cancelled():
                    java_future.cancel(False)
                else:
                    exception = completed.exception()
                    if exception is not None:
                        exception_completer.completeExceptionally(java_future, exception)
                    else:
                        java_future.complete(completed.result())
            finally:
                fallback_loop.close()
        except BaseException as exc:
            exception_completer.completeExceptionally(java_future, exc.__class__.__name__, "".join(traceback.format_exception(exc)))
        return java_future
    task = asyncio.ensure_future(awaitable, loop=loop)
    java_future.cancelInContext(lambda: loop.call_soon_threadsafe(task.cancel))
    def done(completed):
        try:
            if completed.cancelled():
                java_future.cancel(False)
                return
            exception = completed.exception()
            if exception is not None:
                exception_completer.completeExceptionally(java_future, exception)
                return
            java_future.complete(completed.result())
        except BaseException as exc:
            exception_completer.completeExceptionally(java_future, exc.__class__.__name__, "".join(traceback.format_exception(exc)))
    task.add_done_callback(done)
    return java_future

def __micronaut_completion_stage_awaitable(java_loop, time_unit, executor_adapter=None, java_future=None):
    """Create a Python future that a Java ``CompletionStage`` can complete.

    Java calls this when Python code awaits a Java async value. The future is
    created on the running Micronaut loop if one exists, otherwise the helper
    falls back to the current Python event loop. A stage that failed with the
    Python exception of the coroutine behind it fails the future with that
    exception object. If the Python future is
    cancelled, cancellation is propagated back to the Java future when Java
    supplied one.
    """

    try:
        loop = asyncio.get_running_loop()
    except RuntimeError:
        if java_loop is not None:
            loop = __micronaut_install_asyncio_event_loop(java_loop, time_unit, executor_adapter)
            with _CurrentLoopForCall(loop):
                future = loop.create_future()
            if java_future is not None:
                future.add_done_callback(lambda completed: java_future.cancel(False) if completed.cancelled() else None)
            return future
        loop = asyncio.get_event_loop()
    future = loop.create_future()
    if java_future is not None:
        future.add_done_callback(lambda completed: java_future.cancel(False) if completed.cancelled() else None)
    return future

def __micronaut_complete_completion_stage_awaitable(future, value, throwable):
    """Complete a Python future from a Java ``CompletionStage`` callback.

    A future belongs to the thread running its loop. A stage completing on another thread while a
    Python loop drives the awaiting coroutine on the calling thread (a Java caller without a Micronaut
    event loop) hands the completion to that loop, which wakes it up; completing the future directly
    would leave the loop waiting.
    """

    loop = future.get_loop()
    thread_id = _micronaut_loop_thread_id(loop)
    if thread_id is not None and thread_id != threading.get_ident() and not loop.is_closed():
        try:
            loop.call_soon_threadsafe(_micronaut_complete_future, future, value, throwable)
            return
        except RuntimeError:
            # the loop closed between the check and the hand-off (shutdown): complete the future
            # directly rather than leave it pending
            pass
    _micronaut_complete_future(future, value, throwable)


def _micronaut_loop_thread_id(loop):
    """The id of the thread running a standard asyncio loop, or ``None`` when no hand-off is needed.

    ``BaseEventLoop`` records its thread while ``run_forever`` runs (there is no public accessor);
    the Micronaut loop has no thread of its own and its ``call_soon`` queues every callback on the
    Netty event loop already, so a future of it is completed directly.
    """
    if isinstance(loop, _MicronautAsyncioEventLoop):
        return None
    return getattr(loop, "_thread_id", None)


def _micronaut_complete_future(future, value, throwable):
    if future.cancelled():
        return
    if throwable is None:
        future.set_result(value)
    elif _is_java_throwable(throwable):
        future.set_exception(_micronaut_java_failure(throwable))
    else:
        # the Python exception of the coroutine behind the stage (PythonAsyncioRuntime.awaitedFailure)
        future.set_exception(throwable)


# ---------------------------------------------------------------------------
# Python-native streaming: Java publishers as async iterators and back.
#
# The Java half (``PythonAsyncioStreams``) owns the Reactive Streams protocol and marshals every
# signal onto the loop that owns the stream; the classes below own the Python state: pending
# ``__anext__`` futures, the one-item buffer, demand, and the generator's lifecycle.
# ---------------------------------------------------------------------------

_AsyncioStreams = java.type("io.micronaut.context.python.PythonAsyncioStreams")
_MAX_DEMAND = (1 << 63) - 1
# the items one advance of a generator stream delivers before it hands the loop back: a generator
# whose __anext__ never suspends would otherwise hold the loop for as long as the demand lasts
_GENERATOR_ITEMS_PER_TURN = 64
_COMPLETED = object()


def _micronaut_stream_loop():
    """The loop a stream runs on: the running loop, else the Micronaut loop of the current request.

    Streams need a loop that keeps running after the calling function returns, which the
    Micronaut-managed loop does; a request without one (asyncio disabled, the Netty module absent,
    or an event loop beyond ``max-event-loop-contexts``) cannot host a stream and fails here rather
    than falling back to driving the generator synchronously.
    """
    try:
        return asyncio.get_running_loop()
    except RuntimeError:
        pass
    loop = _AsyncioRuntime.currentAsyncioLoop()
    if loop is None:
        raise RuntimeError(
            "Python-native streaming needs the Micronaut asyncio runtime: call as_async_iterable/as_publisher "
            "from a coroutine running on it, or from a request handled by a Netty event loop with "
            "micronaut-context-python-netty on the classpath and micronaut.python.asyncio.enabled=true")
    return loop


def _dispatch_on(loop, micronaut_loop, callback, *args):
    """Run a Java-originated callback on ``loop``: directly when Java already marshalled it onto the
    Micronaut loop, otherwise by hopping onto the plain asyncio loop from the signalling thread."""
    if micronaut_loop is not None:
        callback(*args)
    else:
        loop.call_soon_threadsafe(callback, *args)


class MicronautPublisherIterator:
    """An async iterator (and async context manager) over a Java ``Publisher``.

    One outstanding ``request(1)`` per pending ``__anext__``, nothing buffered, a single lazy
    subscription started by the first iteration, and one cancellation: leaving the ``async with``
    block, ``aclose()``, task cancellation during ``__anext__`` and the consumer's own exit all
    cancel the subscription exactly once. Overlapping ``__anext__`` calls are refused. An item for
    which no iteration is waiting is a publisher that ignored its demand: it is refused rather than
    held, so memory cannot grow with what the publisher chooses to emit.
    """

    def __init__(self, publisher, loop, reactive_context=None):
        self._loop = loop
        self._micronaut_loop = getattr(loop, "_java_loop", None)
        self._java = _AsyncioStreams.iterator(publisher, self._micronaut_loop, self, reactive_context)
        self._waiter = None
        self._terminal = None
        self._closed = False

    def __aiter__(self):
        return self

    async def __aenter__(self):
        return self

    async def __aexit__(self, exc_type, exc, tb):
        await self.aclose()
        return False

    async def __anext__(self):
        if self._waiter is not None:
            raise RuntimeError("as_async_iterable: __anext__ called while a previous __anext__ is still pending")
        if self._closed:
            raise StopAsyncIteration
        if self._terminal is not None:
            self._raise_terminal()
        waiter = self._loop.create_future()
        self._waiter = waiter
        try:
            self._java.request()
        except BaseException:
            self._waiter = None
            self._close()
            raise
        try:
            outcome = await waiter
        except asyncio.CancelledError:
            # the consumer was cancelled while waiting: the upstream demand is withdrawn with it
            self._close()
            raise
        finally:
            self._waiter = None
        if outcome is _COMPLETED:
            self._raise_terminal()
        return outcome

    def _raise_terminal(self):
        terminal = self._terminal
        self._closed = True
        if terminal is None or terminal is _COMPLETED:
            raise StopAsyncIteration
        self._terminal = _COMPLETED
        raise _micronaut_raisable(terminal)

    async def aclose(self):
        """Cancel the subscription; a pending ``__anext__`` ends with ``StopAsyncIteration``."""
        self._close()

    def _close(self):
        if self._closed:
            return
        self._closed = True
        self._java.cancel()
        waiter = self._waiter
        if waiter is not None and not waiter.done():
            waiter.set_result(_COMPLETED)

    # Java entry points (see PythonAsyncioStreams.PublisherIterator)

    def on_next(self, item):
        _dispatch_on(self._loop, self._micronaut_loop, self._deliver, item)

    def on_error(self, throwable):
        _dispatch_on(self._loop, self._micronaut_loop, self._deliver_terminal, _micronaut_java_failure(throwable))

    def on_complete(self):
        _dispatch_on(self._loop, self._micronaut_loop, self._deliver_terminal, _COMPLETED)

    def _deliver(self, item):
        if self._closed or self._terminal is not None:
            return
        waiter = self._waiter
        if waiter is not None and not waiter.done():
            waiter.set_result(item)
            return
        # nothing is waiting for this item, so nothing requested it (the Java subscriber refuses an
        # item beyond its demand before this point); refuse the publisher rather than hold the item
        self._java.cancel()
        self._terminal = RuntimeError("as_async_iterable: the publisher emitted an item that no iteration requested")

    def _deliver_terminal(self, terminal):
        if self._closed or self._terminal is not None:
            return
        self._terminal = terminal
        waiter = self._waiter
        if waiter is not None and not waiter.done():
            waiter.set_result(_COMPLETED)


class _MicronautGeneratorDriver:
    """Advances one async iterator for one Java subscription, on the loop, only with demand.

    Demand arithmetic saturates; the iterator is opened on the first positive demand and advanced
    by at most one ``__anext__`` at a time, by a task that hands the loop back every
    ``_GENERATOR_ITEMS_PER_TURN`` items and continues in a new one. Cancellation cancels the running advance and then
    closes the iterator on the loop; a ``None`` element, an exception and exhaustion each end the
    stream with exactly one terminal signal, after which the Java side is told the iterator has
    been released.
    """

    def __init__(self, loop, source, java_subscription, reactive_context=None):
        self._loop = loop
        self._micronaut_loop = getattr(loop, "_java_loop", None)
        self._source = source
        self._java = java_subscription
        # the reactive context of the Java subscriber: every task of the generator runs in it, so the
        # publishers its body awaits subscribe within the subscriber's Reactor context and its steps run
        # in the subscriber's propagated context, as those of a coroutine scheduled by Java do
        self._context = _micronaut_generator_context(reactive_context)
        self._iterator = None
        self._demand = 0
        self._advancing = None
        self._done = False
        self._cancelled = False
        self._released = False

    # Java entry points (see PythonAsyncioStreams.GeneratorSubscription)

    def request(self, n):
        _dispatch_on(self._loop, self._micronaut_loop, self._request, int(n))

    def cancel(self):
        _dispatch_on(self._loop, self._micronaut_loop, self._cancel)

    def _request(self, n):
        if self._done or self._cancelled:
            return
        self._demand = min(self._demand + n, _MAX_DEMAND)
        self._drain()

    def _drain(self):
        if self._advancing is not None or self._demand <= 0 or self._done or self._cancelled:
            return
        with _CurrentLoopForCall(self._loop):
            self._advancing = self._loop.create_task(self._advance(), context=self._context)
        self._advancing.add_done_callback(self._advanced)

    def _advanced(self, task):
        # a task cancelled before its first step never ran _advance, which releases the stream itself
        # otherwise: the first one opened no iterator, a later one leaves the open iterator to close
        if not task.cancelled():
            return
        self._advancing = None
        if self._iterator is None:
            self._release()
        else:
            with _CurrentLoopForCall(self._loop):
                self._loop.create_task(self._close_iterator(), context=self._context)

    async def _advance(self):
        if self._iterator is None:
            # opened in the task, so a factory runs in the context of the subscriber, as __anext__ does
            try:
                with _CurrentLoopForCall(self._loop):
                    self._iterator = _open_async_iterator(self._source)
            except BaseException as exc:
                self._advancing = None
                self._finish()
                self._java.error(exc)
                self._release()
                return
        delivered = 0
        while self._demand > 0 and not self._done and not self._cancelled and delivered < _GENERATOR_ITEMS_PER_TURN:
            try:
                item = await self._iterator.__anext__()
            except StopAsyncIteration:
                self._advancing = None
                self._finish()
                self._java.complete()
                self._release()
                return
            except asyncio.CancelledError:
                self._advancing = None
                await self._close_iterator()
                return
            except BaseException as exc:
                self._advancing = None
                self._finish()
                self._java.error(exc)
                self._release()
                return
            if self._cancelled or self._done:
                self._advancing = None
                await self._close_iterator()
                return
            if item is None:
                self._advancing = None
                self._finish()
                await self._close_iterator(release=False)
                self._java.error(TypeError(
                    "as_publisher: the async iterator yielded None, which Reactive Streams does not allow; "
                    "yield an explicit envelope object when an empty payload is part of the protocol"))
                self._release()
                return
            self._demand -= 1
            delivered += 1
            self._java.next(item)
            if self._java.isDone():
                # the subscriber cancelled from onNext, or refused the element
                self._advancing = None
                self._finish()
                await self._close_iterator()
                return
        self._advancing = None
        if self._cancelled and self._iterator is not None:
            await self._close_iterator()
            return
        self._drain()

    def _cancel(self):
        if self._done or self._cancelled:
            return
        self._cancelled = True
        self._demand = 0
        if self._advancing is not None:
            self._advancing.cancel()
        elif self._iterator is not None:
            with _CurrentLoopForCall(self._loop):
                self._loop.create_task(self._close_iterator(), context=self._context)
        else:
            self._release()

    def _finish(self):
        self._done = True
        self._demand = 0

    async def _close_iterator(self, release=True):
        iterator = self._iterator
        self._iterator = None
        try:
            aclose = getattr(iterator, "aclose", None) if iterator is not None else None
            if aclose is not None:
                await aclose()
        except BaseException as exc:
            self._loop.call_exception_handler({
                "message": "Exception while closing an async iterator exposed as a Publisher",
                "exception": exc,
            })
        finally:
            if release:
                self._release()

    def _release(self):
        if self._released:
            return
        self._released = True
        self._java.released()


def _micronaut_generator_context(reactive_context):
    """The contextvars of the tasks of a generator stream, or ``None`` for the current ones.

    Started from within a task, a subscriber without a Reactor context of its own inherits the one of
    that task, as a coroutine started by Java does (``__micronaut_asyncio_to_completion_stage``).
    """
    if reactive_context is None:
        return None
    enclosing = _micronaut_reactive_context.get()
    if enclosing is not None:
        reactive_context = reactive_context.inheriting(enclosing)
    context = contextvars.copy_context()
    context.run(_micronaut_reactive_context.set, reactive_context)
    return context


def _open_async_iterator(source):
    """The async iterator of a subscription: a factory is called, an async iterable is iterated."""
    if callable(source) and not hasattr(source, "__aiter__"):
        source = source()
    if not hasattr(source, "__aiter__"):
        raise TypeError(f"as_publisher expects an async generator function or an async iterable, got {type(source).__name__}")
    return source.__aiter__()


class _OneShotAsyncIterable:
    """An already-created async iterator as a source that can be subscribed to once."""

    def __init__(self, iterator):
        self._iterator = iterator

    def __call__(self):
        iterator = self._iterator
        if iterator is None:
            raise RuntimeError("as_publisher: an async iterator can be subscribed to once; pass an async generator function for a cold publisher")
        self._iterator = None
        return iterator


class MicronautPublisherAwaitable:
    """A Java ``Publisher`` returned by an injected member, before anything subscribed to it.

    ``await`` requests one item, completes with it and cancels the subscription (an empty publisher
    awaits to ``None``); ``as_async_iterable`` takes the publisher itself and consumes every item.
    """

    __slots__ = ("publisher", "reactive_context")

    def __init__(self, publisher, reactive_context=None):
        self.publisher = publisher
        # the reactive context of the coroutine that called the member: the subscription happens within it
        self.reactive_context = reactive_context

    def __await__(self):
        return _AsyncioRuntime.awaitPublisher(self.publisher, self.reactive_context).__await__()

    def __repr__(self):
        return f"MicronautPublisherAwaitable({self.publisher!r})"


def __micronaut_publisher_awaitable(publisher, reactive_context=None):
    """Java entry point: the awaitable view of a publisher returned by a Java member."""
    return MicronautPublisherAwaitable(publisher, reactive_context)


def as_async_iterable(publisher):
    """Consume a Java ``Publisher`` with ``async for``, one item per iteration.

    Use it as an async context manager so leaving the loop early cancels the subscription::

        async with as_async_iterable(service.updates()) as updates:
            async for update in updates:
                ...

    Iterating to exhaustion closes the subscription as well; ``aclose()`` does so explicitly.
    """
    reactive_context = _micronaut_reactive_context.get()
    if isinstance(publisher, MicronautPublisherAwaitable):
        if publisher.reactive_context is not None:
            reactive_context = publisher.reactive_context
        publisher = publisher.publisher
    return MicronautPublisherIterator(publisher, _micronaut_stream_loop(), reactive_context)


def as_publisher(source):
    """Expose an async generator function (or another async iterable factory) as a Java ``Publisher``.

    Each subscription calls the factory for an iterator of its own and advances it only as the
    subscriber requests elements; cancelling the subscription closes the iterator. An async
    iterator object instead of a factory yields a publisher that can be subscribed to once.
    Elements must not be ``None``.
    """
    loop = _micronaut_stream_loop()
    if not callable(source) and hasattr(source, "__anext__"):
        source = _OneShotAsyncIterable(source)
    elif not callable(source) and not hasattr(source, "__aiter__"):
        raise TypeError(f"as_publisher expects an async generator function or an async iterable, got {type(source).__name__}")

    def start(java_subscription, reactive_context=None):
        return _MicronautGeneratorDriver(loop, source, java_subscription, reactive_context)

    return _AsyncioStreams.publisher(start, getattr(loop, "_java_loop", None))


def __micronaut_async_iterator_publisher(iterator, java_loop, time_unit, executor_adapter=None):
    """Java entry point: the Publisher of an async generator object a bridge method returned."""
    if java_loop is not None:
        loop = __micronaut_install_asyncio_event_loop(java_loop, time_unit, executor_adapter)
        with _CurrentLoopForCall(loop):
            return as_publisher(iterator)
    return as_publisher(iterator)
