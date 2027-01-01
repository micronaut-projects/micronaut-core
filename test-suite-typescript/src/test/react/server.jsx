// The server bundle of the React tests, which the build writes with esbuild to views/ssr-components.mjs. The React
// module of Micronaut Views reads React and ReactDOMServer from it, and a page component by the name its view gives.
import React from "react";
import * as ReactDOMServer from "react-dom/server";

import App from "./components/App.jsx";

export { React, ReactDOMServer, App };
