use anyhow::Result;
use mdns_sd::{ServiceDaemon, ServiceInfo};
use std::collections::HashMap;

use crate::identity::DeviceIdentity;
use crate::pairing::DEFAULT_PORT;

pub struct MdnsAdvertiser {
    _daemon: ServiceDaemon,
}

impl MdnsAdvertiser {
    pub fn start(identity: &DeviceIdentity) -> Result<Self> {
        let daemon = ServiceDaemon::new()?;
        let service_type = "_myphone._tcp.local.";
        let instance_name = format!("myphone-{}", identity.device_id);
        let host_name = format!("{}.local.", identity.device_name.replace(' ', "-"));

        let mut properties = HashMap::new();
        properties.insert("v".to_string(), "1".to_string());
        properties.insert("id".to_string(), identity.device_id.clone());
        properties.insert("name".to_string(), identity.device_name.clone());
        properties.insert("platform".to_string(), "linux".to_string());

        let service_info = ServiceInfo::new(
            service_type,
            &instance_name,
            &host_name,
            "",
            DEFAULT_PORT,
            properties,
        )?
        .enable_addr_auto();

        daemon.register(service_info)?;

        Ok(Self { _daemon: daemon })
    }
}
