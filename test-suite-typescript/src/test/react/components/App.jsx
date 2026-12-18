import React from "react";

// The page of the React tests: it reads the props a controller returns, a property and a method of a Java object
// among them.
export default function App({ name, obj, url }) {
    return (
        <html>
        <head>
            <title>Hello World!</title>
            <meta charSet="UTF-8"/>
        </head>
        <body>
            <p>Hello there {name}, I'm saying hi from SSR React!</p>
            <p>URL is {url}</p>
            <p>Reading a property works: {obj.foo}</p>
            <p>Reading a null works: {obj.bar}</p>
            <p>Calling a method works: {obj.sayGoodbye("Bob")}</p>
        </body>
        </html>
    );
}
