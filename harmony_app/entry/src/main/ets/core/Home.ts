import { Snapshot, Vehicle } from './Models';
import { customStats } from './Garage';
// A phone archive can be incomplete or edited. Its totals belong in driving history.
export function homeMetrics(s: Snapshot, gauge: string, vehicle: Vehicle | null, kind: string, refuel: number[] = []): number[] {
  if (kind === 'refuel') return refuel.slice();
  if (!vehicle) return [];
  if (kind === 'custom') return customStats(s, gauge, vehicle);
  return kind === 'total' ? [vehicle.totalDistance, vehicle.totalDuration, vehicle.totalFuel] :
    [vehicle.currentDistance, vehicle.currentDuration, vehicle.currentFuel];
}
