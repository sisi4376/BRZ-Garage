export class VehicleProfile {
  constructor(readonly index: number, readonly body: string, readonly automatic: boolean) {}
  get transmission(): string { return this.automatic ? '6AT' : '6MT'; }
  get title(): string { return 'Subaru BRZ ' + this.body + ' ' + this.transmission; }
}

export const VEHICLE_PROFILES: VehicleProfile[] = [
  new VehicleProfile(4, 'ZD8', false), new VehicleProfile(1, 'ZC6', false),
  new VehicleProfile(17, 'ZD8', true), new VehicleProfile(16, 'ZC6', true)
];

export function findVehicleProfile(index: number): VehicleProfile | undefined {
  return VEHICLE_PROFILES.find((profile: VehicleProfile) => profile.index === index);
}
