import { renderToStaticMarkup, renderToString } from "react-dom/server";
import { App } from "./App";
import { TopNav } from "./components/TopNav";
import { RouterProvider } from "./lib/router";
import { StoreProvider } from "./lib/store";

export function render(url: string): string {
  return renderToString(<App initialUrl={url} />);
}

export function renderTopNav(url: string): string {
  return renderToStaticMarkup(
    <RouterProvider initialUrl={url}>
      <StoreProvider>
        <TopNav />
      </StoreProvider>
    </RouterProvider>
  );
}
