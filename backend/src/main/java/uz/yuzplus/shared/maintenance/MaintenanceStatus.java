package uz.yuzplus.shared.maintenance;

/**
 * SA6-5: texnik ishlar rejimi hozir yoqilganmi — boshqa modullar uchun ochiq API (amalga oshirish — identity moduli). Masalan,
 * bildirishnomalar oqimi rejim boshlanganda ochiq ulanishlarni yopadi.
 */
public interface MaintenanceStatus {

    boolean maintenanceActive();
}
