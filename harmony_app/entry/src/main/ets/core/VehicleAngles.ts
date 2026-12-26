// Picker entries are the overview views. Gestures also reach detail views.
export const OVERVIEW_ANGLES: string[] = ['front', 'side', 'rear', 'tail', 'rearLeft', 'left', 'frontLeft', 'nose', 'top:tail', 'top:side', 'top:nose', 'top:left'];
export const ANGLE_LABELS: Record<string, string> = {
  'front': '右前',
  'side': '右侧',
  'rear': '右后',
  'tail': '正后',
  'rearLeft': '左后',
  'left': '左侧',
  'frontLeft': '左前',
  'nose': '正前',
  'top:tail': '顶视 ↑',
  'top:side': '顶视 →',
  'top:nose': '顶视 ↓',
  'top:left': '顶视 ←',
  'rightFront': '右前轮',
  'rightRear': '右后轮',
  'leftFront': '左前轮',
  'leftRear': '左后轮',
  'grille': '前格栅',
  'trunk': '车尾',
  'plate': '前牌',
  'plateAngle': '前牌斜视',
  'rearPlate': '后牌',
  'rearPlateAngle': '后牌斜视',
  'glass:tail': '车顶 ↑',
  'glass:side': '车顶 →',
  'glass:nose': '车顶 ↓',
  'glass:left': '车顶 ←'
};
export function knownAngle(angle: string): boolean {
  return Object.keys(ANGLE_LABELS).includes(angle);
}
export function vehicleAngle(angle: string): string {
  return knownAngle(angle) ? angle : 'front';
}
