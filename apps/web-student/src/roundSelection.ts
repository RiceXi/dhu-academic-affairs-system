export function retainAvailableRound(selected: string, options: { id: number | bigint }[]) {
  return options.some(option => String(option.id) === selected) ? selected : "";
}
