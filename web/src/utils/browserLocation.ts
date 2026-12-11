export function replaceBrowserLocation(
  destination: string,
  replace: (url: string) => void = window.location.replace.bind(window.location),
): void {
  replace(destination);
}
